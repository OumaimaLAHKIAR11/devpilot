package ma.ensias.devpilot.buildtestserver.snapshot;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;

import org.apache.commons.compress.archivers.zip.UnixStat;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ValidatedSnapshotTest {

    private static final String COMMIT_SHA = "c".repeat(40);
    private static final String ENTRY_PATH = "src/main.txt";

    @TempDir
    Path temporaryDirectory;

    @Test
    void copiesEntryIncrementallyAndLeavesDestinationOpen() throws Exception {
        byte[] content = new byte[256 * 1024];
        for (int index = 0; index < content.length; index++) {
            content[index] = (byte) (index % 251);
        }
        try (SnapshotFixture fixture = createFixture(content)) {
            TrackingOutputStream destination = new TrackingOutputStream();

            long copied = fixture.validated().copyEntryTo(
                    fixture.file(),
                    destination,
                    content.length,
                    deadlineAfter(Duration.ofSeconds(10))
            );

            assertEquals(content.length, copied);
            assertArrayEquals(content, destination.toByteArray());
            assertTrue(destination.writeCalls > 1);
            assertTrue(destination.maximumWriteLength <= 16_384);
            assertFalse(destination.closed);
        }
    }

    @Test
    void rejectsUnknownAndMetadataMismatchedEntries() throws Exception {
        byte[] content = bytes("entry");
        try (SnapshotFixture fixture = createFixture(content)) {
            SnapshotFileEntry unknown = entry("other.txt", content);
            SnapshotFileEntry mismatched = new SnapshotFileEntry(
                    ENTRY_PATH,
                    content.length,
                    "0".repeat(64)
            );

            assertThrows(
                    IllegalArgumentException.class,
                    () -> fixture.validated().copyEntryTo(
                            unknown,
                            new ByteArrayOutputStream(),
                            content.length,
                            deadlineAfter(Duration.ofSeconds(1))
                    )
            );
            assertThrows(
                    IllegalArgumentException.class,
                    () -> fixture.validated().copyEntryTo(
                            mismatched,
                            new ByteArrayOutputStream(),
                            content.length,
                            deadlineAfter(Duration.ofSeconds(1))
                    )
            );
        }
    }

    @Test
    void rejectsCopyAfterValidatedSnapshotIsClosed() throws Exception {
        byte[] content = bytes("entry");
        SnapshotFixture fixture = createFixture(content);
        try {
            fixture.validated().close();
            assertThrows(
                    IllegalStateException.class,
                    () -> fixture.validated().copyEntryTo(
                            fixture.file(),
                            new ByteArrayOutputStream(),
                            content.length,
                            deadlineAfter(Duration.ofSeconds(1))
                    )
            );
        } finally {
            fixture.close();
        }
    }

    @Test
    void enforcesMaximumByteLimitBeforeWriting() throws Exception {
        byte[] content = bytes("entry");
        try (SnapshotFixture fixture = createFixture(content)) {
            TrackingOutputStream destination = new TrackingOutputStream();

            assertThrows(
                    IOException.class,
                    () -> fixture.validated().copyEntryTo(
                            fixture.file(),
                            destination,
                            content.length - 1,
                            deadlineAfter(Duration.ofSeconds(1))
                    )
            );
            assertEquals(0, destination.size());
            assertFalse(destination.closed);
        }
    }

    @Test
    void rejectsExpiredDeadlineBeforeWriting() throws Exception {
        byte[] content = bytes("entry");
        try (SnapshotFixture fixture = createFixture(content)) {
            TrackingOutputStream destination = new TrackingOutputStream();

            assertThrows(
                    IOException.class,
                    () -> fixture.validated().copyEntryTo(
                            fixture.file(),
                            destination,
                            content.length,
                            System.nanoTime() - 1
                    )
            );
            assertEquals(0, destination.size());
            assertFalse(destination.closed);
        }
    }

    @Test
    void rejectsDeadlineExceededDuringCopy() throws Exception {
        byte[] content = bytes("entry");
        try (SnapshotFixture fixture = createFixture(content)) {
            long deadline = deadlineAfter(Duration.ofMillis(100));
            CountDownLatch writeStarted = new CountDownLatch(1);
            CountDownLatch allowWriteToFinish = new CountDownLatch(1);
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                OutputStream blockingDestination = new OutputStream() {
                    @Override
                    public void write(int value) {
                        throw new UnsupportedOperationException("bulk write expected");
                    }

                    @Override
                    public void write(byte[] buffer, int offset, int length)
                            throws IOException {
                        writeStarted.countDown();
                        try {
                            if (!allowWriteToFinish.await(5, TimeUnit.SECONDS)) {
                                throw new IOException("timed out waiting to finish copy");
                            }
                        } catch (InterruptedException exception) {
                            Thread.currentThread().interrupt();
                            throw new IOException("copy interrupted", exception);
                        }
                    }
                };
                Future<Long> copy = executor.submit(() -> fixture.validated().copyEntryTo(
                        fixture.file(),
                        blockingDestination,
                        content.length,
                        deadline
                ));
                assertTrue(writeStarted.await(5, TimeUnit.SECONDS));
                while (System.nanoTime() - deadline < 0) {
                    Thread.yield();
                }
                allowWriteToFinish.countDown();
                assertTrue(assertThrows(
                        java.util.concurrent.ExecutionException.class,
                        () -> copy.get(5, TimeUnit.SECONDS)
                ).getCause() instanceof IOException);
            } finally {
                allowWriteToFinish.countDown();
                executor.shutdownNow();
            }
        }
    }

    @Test
    void rejectsSizeMismatchAfterArchiveChanges() throws Exception {
        byte[] content = bytes("original content");
        try (SnapshotFixture fixture = createFixture(content)) {
            Files.write(
                    fixture.privateArchive(),
                    new byte[0],
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING
            );

            assertThrows(
                    IOException.class,
                    () -> fixture.validated().copyEntryTo(
                            fixture.file(),
                            new ByteArrayOutputStream(),
                            content.length,
                            deadlineAfter(Duration.ofSeconds(1))
                    )
            );
        }
    }

    @Test
    void rejectsHashMismatchAfterArchiveChanges() throws Exception {
        byte[] content = bytes("original content");
        byte[] changed = bytes("modified content");
        assertEquals(content.length, changed.length);
        try (SnapshotFixture fixture = createFixture(content)) {
            Files.write(
                    fixture.privateArchive(),
                    storedZip(ENTRY_PATH, changed),
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING
            );

            assertThrows(
                    IOException.class,
                    () -> fixture.validated().copyEntryTo(
                            fixture.file(),
                            new ByteArrayOutputStream(),
                            content.length,
                            deadlineAfter(Duration.ofSeconds(1))
                    )
            );
        }
    }

    @Test
    void destinationWriteFailureDoesNotCorruptValidatedSnapshot() throws Exception {
        byte[] content = bytes("entry");
        try (SnapshotFixture fixture = createFixture(content)) {
            OutputStream failingDestination = new OutputStream() {
                @Override
                public void write(int value) throws IOException {
                    throw new IOException("destination failed");
                }

                @Override
                public void write(byte[] buffer, int offset, int length)
                        throws IOException {
                    throw new IOException("destination failed");
                }
            };

            assertThrows(
                    IOException.class,
                    () -> fixture.validated().copyEntryTo(
                            fixture.file(),
                            failingDestination,
                            content.length,
                            deadlineAfter(Duration.ofSeconds(1))
                    )
            );

            ByteArrayOutputStream retryDestination = new ByteArrayOutputStream();
            assertEquals(
                    content.length,
                    fixture.validated().copyEntryTo(
                            fixture.file(),
                            retryDestination,
                            content.length,
                            deadlineAfter(Duration.ofSeconds(1))
                    )
            );
            assertArrayEquals(content, retryDestination.toByteArray());
        }
    }

    @Test
    void closeWaitsUntilConcurrentEntryCopyFinishes() throws Exception {
        byte[] content = bytes("concurrent entry copy");
        SnapshotFixture fixture = createFixture(content);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch writeStarted = new CountDownLatch(1);
        CountDownLatch allowWriteToFinish = new CountDownLatch(1);
        CountDownLatch closeAttempting = new CountDownLatch(1);
        AtomicLong copyThreadId = new AtomicLong(-1);
        AtomicLong closeThreadId = new AtomicLong(-1);
        try {
            OutputStream blockingDestination = new OutputStream() {
                @Override
                public void write(int value) throws IOException {
                    throw new UnsupportedOperationException("bulk write expected");
                }

                @Override
                public void write(byte[] buffer, int offset, int length)
                        throws IOException {
                    copyThreadId.set(Thread.currentThread().threadId());
                    writeStarted.countDown();
                    try {
                        if (!allowWriteToFinish.await(5, TimeUnit.SECONDS)) {
                            throw new IOException("timed out waiting to finish copy");
                        }
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new IOException("copy interrupted", exception);
                    }
                }
            };

            Future<Long> copy = executor.submit(() -> fixture.validated().copyEntryTo(
                    fixture.file(),
                    blockingDestination,
                    content.length,
                    deadlineAfter(Duration.ofSeconds(10))
            ));
            assertTrue(writeStarted.await(5, TimeUnit.SECONDS));

            Future<?> close = executor.submit(() -> {
                closeThreadId.set(Thread.currentThread().threadId());
                closeAttempting.countDown();
                fixture.validated().close();
                return null;
            });
            assertTrue(closeAttempting.await(5, TimeUnit.SECONDS));
            awaitBlockedOnMonitor(
                    closeThreadId.get(),
                    copyThreadId.get(),
                    Duration.ofSeconds(5)
            );
            assertFalse(close.isDone(), "close must wait while the copy owns the monitor");

            allowWriteToFinish.countDown();
            assertEquals(content.length, copy.get(5, TimeUnit.SECONDS));
            close.get(5, TimeUnit.SECONDS);
            assertThrows(
                    IllegalStateException.class,
                    () -> fixture.validated().copyEntryTo(
                            fixture.file(),
                            new ByteArrayOutputStream(),
                            content.length,
                            deadlineAfter(Duration.ofSeconds(1))
                    )
            );
        } finally {
            allowWriteToFinish.countDown();
            executor.shutdownNow();
            fixture.close();
        }
    }

    private static void awaitBlockedOnMonitor(
            long blockedThreadId,
            long ownerThreadId,
            Duration timeout
    ) {
        ThreadMXBean threadBean = ManagementFactory.getThreadMXBean();
        long deadline = deadlineAfter(timeout);
        while (System.nanoTime() - deadline < 0) {
            ThreadInfo threadInfo = threadBean.getThreadInfo(blockedThreadId);
            if (threadInfo == null) {
                throw new AssertionError("Close thread terminated before blocking on the monitor");
            }
            if (threadInfo.getThreadState() == Thread.State.BLOCKED
                    && threadInfo.getLockOwnerId() == ownerThreadId) {
                return;
            }
            Thread.onSpinWait();
        }
        ThreadInfo threadInfo = threadBean.getThreadInfo(blockedThreadId);
        throw new AssertionError(
                "Close thread did not block on the copy monitor; state="
                        + (threadInfo == null ? "TERMINATED" : threadInfo.getThreadState())
                        + ", lockOwnerId="
                        + (threadInfo == null ? -1 : threadInfo.getLockOwnerId())
        );
    }

    private SnapshotFixture createFixture(byte[] content) throws Exception {
        SnapshotFileEntry file = entry(ENTRY_PATH, content);
        Path sourceDirectory = Files.createDirectory(
                temporaryDirectory.resolve(UUID.randomUUID().toString())
        );
        Path sourceArchive = Files.write(
                sourceDirectory.resolve("snapshot.zip"),
                storedZip(ENTRY_PATH, content)
        );
        WorkspaceSnapshot source = new WorkspaceSnapshot(
                new SnapshotManifest(COMMIT_SHA, List.of(file)),
                sourceDirectory,
                sourceArchive,
                Files.size(sourceArchive)
        );
        Path validationRoot = temporaryDirectory.resolve("validated-snapshots");
        SnapshotArchiveProperties properties = new SnapshotArchiveProperties();
        properties.setMaximumEntryCount(10);
        properties.setMaximumFileBytes(10_000_000);
        properties.setMaximumExpandedBytes(20_000_000);
        properties.setValidationTimeout(Duration.ofMinutes(1));

        try {
            ValidatedSnapshot validated =
                    new SnapshotArchiveValidator(properties, validationRoot).validate(source);
            Path privateArchive;
            try (var directories = Files.list(validationRoot)) {
                privateArchive = directories.findFirst()
                        .orElseThrow()
                        .resolve("snapshot.zip");
            }
            return new SnapshotFixture(
                    source,
                    validated,
                    file,
                    privateArchive
            );
        } catch (Exception exception) {
            source.close();
            throw exception;
        }
    }

    private static byte[] storedZip(String name, byte[] content) throws IOException {
        CRC32 crc = new CRC32();
        crc.update(content);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipArchiveOutputStream output = new ZipArchiveOutputStream(bytes)) {
            ZipArchiveEntry entry = new ZipArchiveEntry(name);
            entry.setUnixMode(UnixStat.FILE_FLAG | 0644);
            entry.setMethod(ZipEntry.STORED);
            entry.setSize(content.length);
            entry.setCompressedSize(content.length);
            entry.setCrc(crc.getValue());
            output.putArchiveEntry(entry);
            output.write(content);
            output.closeArchiveEntry();
        }
        return bytes.toByteArray();
    }

    private static SnapshotFileEntry entry(String path, byte[] content) {
        return new SnapshotFileEntry(path, content.length, sha256(content));
    }

    private static byte[] bytes(String value) {
        return value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(content)
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static long deadlineAfter(Duration duration) {
        return System.nanoTime() + duration.toNanos();
    }

    private final class SnapshotFixture implements AutoCloseable {

        private final WorkspaceSnapshot source;
        private final ValidatedSnapshot validated;
        private final SnapshotFileEntry file;
        private final Path privateArchive;

        private SnapshotFixture(
                WorkspaceSnapshot source,
                ValidatedSnapshot validated,
                SnapshotFileEntry file,
                Path privateArchive
        ) {
            this.source = source;
            this.validated = validated;
            this.file = file;
            this.privateArchive = privateArchive;
        }

        private ValidatedSnapshot validated() {
            return validated;
        }

        private SnapshotFileEntry file() {
            return file;
        }

        private Path privateArchive() {
            return privateArchive;
        }

        @Override
        public void close() throws IOException {
            try {
                validated.close();
            } finally {
                source.close();
            }
        }
    }

    private static final class TrackingOutputStream extends ByteArrayOutputStream {

        private int writeCalls;
        private int maximumWriteLength;
        private boolean closed;

        @Override
        public synchronized void write(byte[] buffer, int offset, int length) {
            writeCalls++;
            maximumWriteLength = Math.max(maximumWriteLength, length);
            super.write(buffer, offset, length);
        }

        @Override
        public void close() throws IOException {
            closed = true;
            super.close();
        }
    }
}
