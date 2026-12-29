package ma.ensias.devpilot.buildtestserver.snapshot;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;

import org.apache.commons.compress.archivers.zip.UnixStat;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class RunWorkspaceManagerTest {

    private static final String COMMIT_SHA = "d".repeat(40);

    @TempDir
    Path temporaryDirectory;

    @Test
    void extractsNestedFilesWithExactBytesAndDoesNotOwnSnapshot() throws Exception {
        byte[] content = bytes("build input");
        try (SnapshotFixture fixture = fixture(Map.of("src/main/input.txt", content))) {
            RunWorkspaceManager manager = manager("successful");
            try (RunWorkspace workspace = manager.materialize(fixture.snapshot())) {
                try (RunWorkspace.OperationLease operation = workspace.acquireOperation()) {
                    assertArrayEquals(
                            content,
                            Files.readAllBytes(operation.rootDirectory()
                                    .resolve("src/main/input.txt"))
                    );
                    assertTrue(Files.isDirectory(
                            operation.rootDirectory().resolve("src/main")
                    ));
                }
            }
            ByteArrayOutputStream copied = new ByteArrayOutputStream();
            assertEquals(
                    content.length,
                    fixture.snapshot().copyEntryTo(
                            fixture.files().get(0),
                            copied,
                            content.length,
                            System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                    )
            );
            assertArrayEquals(content, copied.toByteArray());
        }
    }

    @Test
    void createsUniqueWorkspacesForConcurrentRuns() throws Exception {
        try (SnapshotFixture fixture = fixture(Map.of("src/a.txt", bytes("parallel")))) {
            RunWorkspaceManager manager = manager("parallel");
            ExecutorService executor = Executors.newFixedThreadPool(2);
            try {
                Future<RunWorkspace> first = executor.submit(
                        () -> manager.materialize(fixture.snapshot())
                );
                Future<RunWorkspace> second = executor.submit(
                        () -> manager.materialize(fixture.snapshot())
                );
                try (RunWorkspace one = first.get(5, TimeUnit.SECONDS);
                     RunWorkspace two = second.get(5, TimeUnit.SECONDS)) {
                    try (RunWorkspace.OperationLease oneOperation = one.acquireOperation();
                         RunWorkspace.OperationLease twoOperation = two.acquireOperation()) {
                        assertNotEquals(
                                oneOperation.rootDirectory(),
                                twoOperation.rootDirectory()
                        );
                        assertArrayEquals(
                                bytes("parallel"),
                                Files.readAllBytes(
                                        oneOperation.rootDirectory().resolve("src/a.txt")
                                )
                        );
                        assertArrayEquals(
                                bytes("parallel"),
                                Files.readAllBytes(
                                        twoOperation.rootDirectory().resolve("src/a.txt")
                                )
                        );
                    }
                }
            } finally {
                executor.shutdownNow();
            }
        }
    }

    @Test
    void rejectsWindowsReservedNamesAndTrailingDots() throws Exception {
        for (String path : List.of(
                "CON",
                "NUL.txt",
                "COM1.log",
                "COM\u00b9.txt",
                "CONIN$",
                "CON .txt",
                "bad?.txt",
                "folder/name."
        )) {
            try (SnapshotFixture fixture = fixture(Map.of(path, bytes("x")))) {
                RunWorkspaceException exception = assertThrows(
                        RunWorkspaceException.class,
                        () -> manager("unsafe-" + UUID.randomUUID())
                                .materialize(fixture.snapshot())
                );
                assertEquals(RunWorkspaceException.Code.INVALID_PATH, exception.code());
            }
        }
    }

    @Test
    void snapshotEntryContractRejectsTraversalAbsoluteAndAdsPaths() {
        byte[] content = bytes("x");
        String digest;
        try {
            digest = HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(content)
            );
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new AssertionError(exception);
        }
        for (String path : List.of("../escape", "/absolute", "C:/drive", "file:stream")) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new SnapshotFileEntry(path, content.length, digest)
            );
        }
    }

    @Test
    void rejectsCaseInsensitiveAndUnicodeNormalizationCollisions() throws Exception {
        assertInvalidPath(Map.of("Folder/a.txt", bytes("1"), "folder/A.txt", bytes("2")));
        assertInvalidPath(Map.of("\u00e9.txt", bytes("1"), "e\u0301.txt", bytes("2")));
    }

    @Test
    void rejectsFileAndDirectoryPrefixCollision() throws Exception {
        assertInvalidPath(Map.of("a", bytes("file"), "a/b.txt", bytes("child")));
    }

    @Test
    void enforcesFileCountAndRunByteLimits() throws Exception {
        try (SnapshotFixture fixture = fixture(Map.of(
                "a.txt", bytes("one"),
                "b.txt", bytes("two")
        ))) {
            RunWorkspaceProperties properties = properties("count-limit");
            properties.setMaximumRunBytes(5);
            properties.setMaximumAggregateBytes(5);
            RunWorkspaceManager manager = new RunWorkspaceManager(properties, archiveProperties());
            RunWorkspaceException exception = assertThrows(
                    RunWorkspaceException.class,
                    () -> manager.materialize(fixture.snapshot())
            );
            assertEquals(RunWorkspaceException.Code.LIMIT_EXCEEDED, exception.code());
            properties = properties("entry-limit");
            properties.setMaximumRunBytes(100);
            properties.setMaximumAggregateBytes(100);
            SnapshotArchiveProperties archive = archiveProperties();
            archive.setMaximumEntryCount(1);
            RunWorkspaceManager entryLimited = new RunWorkspaceManager(properties, archive);
            assertEquals(
                    RunWorkspaceException.Code.LIMIT_EXCEEDED,
                    assertThrows(
                            RunWorkspaceException.class,
                            () -> entryLimited.materialize(fixture.snapshot())
                    ).code()
            );
        }
    }

    @Test
    void enforcesPathDepthComponentLengthAndIndividualFileLimit() throws Exception {
        try (SnapshotFixture deepFixture = fixture(Map.of("a/b/c.txt", bytes("x")));
             SnapshotFixture unicodeFixture = fixture(Map.of("\u00e9.txt", bytes("x")));
             SnapshotFixture largeFixture = fixture(Map.of("large.txt", bytes("1234")));
             SnapshotFixture longPathFixture = fixture(Map.of("long.txt", bytes("x")))) {
            RunWorkspaceProperties depthProperties = properties("depth");
            depthProperties.setMaximumPathDepth(2);
            assertEquals(
                    RunWorkspaceException.Code.INVALID_PATH,
                    assertThrows(
                            RunWorkspaceException.class,
                            () -> new RunWorkspaceManager(depthProperties, archiveProperties())
                                    .materialize(deepFixture.snapshot())
                    ).code()
            );
            RunWorkspaceProperties componentProperties = properties("component");
            componentProperties.setMaximumComponentBytes(1);
            assertEquals(
                    RunWorkspaceException.Code.INVALID_PATH,
                    assertThrows(
                            RunWorkspaceException.class,
                            () -> new RunWorkspaceManager(
                                    componentProperties,
                                    archiveProperties()
                            ).materialize(unicodeFixture.snapshot())
                    ).code()
            );
            SnapshotArchiveProperties fileLimit = archiveProperties();
            fileLimit.setMaximumFileBytes(3);
            assertEquals(
                    RunWorkspaceException.Code.LIMIT_EXCEEDED,
                    assertThrows(
                            RunWorkspaceException.class,
                            () -> new RunWorkspaceManager(
                                    properties("file-limit"),
                                    fileLimit
                            ).materialize(largeFixture.snapshot())
                    ).code()
            );
            RunWorkspaceProperties pathLengthProperties = properties("path-length");
            pathLengthProperties.setMaximumRelativePathBytes(4);
            assertEquals(
                    RunWorkspaceException.Code.INVALID_PATH,
                    assertThrows(
                            RunWorkspaceException.class,
                            () -> new RunWorkspaceManager(
                                    pathLengthProperties,
                                    archiveProperties()
                            ).materialize(longPathFixture.snapshot())
                    ).code()
            );
        }
    }

    @Test
    void enforcesRelativePathLimitInUtf8BytesForMultibyteNames() throws Exception {
        String exactly240Bytes = "\ud83d\ude00".repeat(60);
        String over240Bytes = "\ud83d\ude00".repeat(61);
        try (SnapshotFixture valid = fixture(Map.of(exactly240Bytes, bytes("ok")));
             SnapshotFixture tooLong = fixture(Map.of(over240Bytes, bytes("no")))) {
            try (RunWorkspace workspace = manager("unicode-path").materialize(valid.snapshot())) {
                try (RunWorkspace.OperationLease operation = workspace.acquireOperation()) {
                    assertArrayEquals(
                            bytes("ok"),
                            Files.readAllBytes(
                                    operation.rootDirectory().resolve(exactly240Bytes)
                            )
                    );
                }
            }
            assertEquals(
                    RunWorkspaceException.Code.INVALID_PATH,
                    assertThrows(
                            RunWorkspaceException.class,
                            () -> manager("unicode-path-too-long").materialize(tooLong.snapshot())
                    ).code()
            );
        }
    }

    @Test
    void validatesAbsolutePathLengthForLegacyWindowsDeployments() throws Exception {
        assertDoesNotThrow(() -> RunWorkspaceManager.validateAbsolutePathLength(
                "C:\\" + "a".repeat(256),
                true
        ));
        assertEquals(
                RunWorkspaceException.Code.INVALID_PATH,
                assertThrows(
                        RunWorkspaceException.class,
                        () -> RunWorkspaceManager.validateAbsolutePathLength(
                                "C:\\" + "a".repeat(257),
                                true
                        )
                ).code()
        );
        assertDoesNotThrow(() -> RunWorkspaceManager.validateAbsolutePathLength(
                "C:\\" + "a".repeat(300),
                false
        ));
    }

    @Test
    void rejectsExpiredExtractionDeadlineAndRollsBack() throws Exception {
        try (SnapshotFixture fixture = fixture(Map.of("a.txt", bytes("x")))) {
            RunWorkspaceProperties properties = properties("timeout");
            properties.setExtractionTimeout(Duration.ofNanos(1));
            RunWorkspaceException exception = assertThrows(
                    RunWorkspaceException.class,
                    () -> new RunWorkspaceManager(properties, archiveProperties())
                            .materialize(fixture.snapshot())
            );
            assertEquals(RunWorkspaceException.Code.EXTRACTION_FAILED, exception.code());
            assertDirectoryEmpty(properties.getRoot());
        }
    }

    @Test
    void extractionTimeoutAfterPartialExtractionRollsBackStagingWorkspace() throws Exception {
        try (SnapshotFixture fixture = fixture(Map.of(
                "a.txt", bytes("first completed file"),
                "b.txt", bytes("second partial file")
        ))) {
            RunWorkspaceProperties properties = properties("partial-timeout");
            properties.setExtractionTimeout(Duration.ofMinutes(1));
            AtomicLong clock = new AtomicLong(System.nanoTime());
            AtomicLong copies = new AtomicLong();
            AtomicLong stagingFilesSeenDuringRollback = new AtomicLong(-1);
            AtomicReference<Boolean> completedFileSeen = new AtomicReference<>(false);
            AtomicReference<Boolean> partialFileSeen = new AtomicReference<>(false);
            RunWorkspaceTreeCleaner cleaner = staging -> {
                try (var entries = Files.list(staging)) {
                    List<Path> stagedEntries = entries.toList();
                    stagingFilesSeenDuringRollback.set(stagedEntries.size());
                    completedFileSeen.set(Files.exists(staging.resolve("a.txt")));
                    partialFileSeen.set(stagedEntries.stream().anyMatch(path ->
                            path.getFileName().toString().endsWith(".part")));
                }
                RunWorkspace.deleteTreeWithoutFollowingLinks(staging);
            };
            RunWorkspaceManager.EntryCopier copier = (snapshot, file, destination, max, deadline) -> {
                long copied = snapshot.copyEntryTo(file, destination, max, deadline);
                if (copies.incrementAndGet() == 2) {
                    clock.addAndGet(TimeUnit.MINUTES.toNanos(2));
                }
                return copied;
            };
            RunWorkspaceManager manager = new RunWorkspaceManager(
                    properties,
                    archiveProperties(),
                    cleaner,
                    clock::get,
                    copier
            );

            RunWorkspaceException exception = assertThrows(
                    RunWorkspaceException.class,
                    () -> manager.materialize(fixture.snapshot())
            );

            assertEquals(RunWorkspaceException.Code.EXTRACTION_FAILED, exception.code());
            assertTrue(stagingFilesSeenDuringRollback.get() > 0,
                    "rollback should observe the partially extracted staging tree");
            assertTrue(completedFileSeen.get(), "the first file should be finalized before timeout");
            assertTrue(partialFileSeen.get(), "the second file should be partial at timeout");
            assertDirectoryEmpty(properties.getRoot());
        }
    }

    @Test
    void rejectsConcurrentMaterializationWhenCapacityIsOccupied() throws Exception {
        try (SnapshotFixture fixture = fixture(Map.of("a.txt", bytes("x")))) {
            RunWorkspaceProperties properties = properties("capacity");
            properties.setMaximumConcurrentMaterializations(1);
            RunWorkspaceManager manager = new RunWorkspaceManager(properties, archiveProperties());
            ExecutorService executor = Executors.newSingleThreadExecutor();
            CountDownLatch attempting = new CountDownLatch(1);
            AtomicLong threadId = new AtomicLong(-1);
            long lockOwnerId = Thread.currentThread().threadId();
            try {
                Future<RunWorkspace> first;
                synchronized (fixture.snapshot()) {
                    first = executor.submit(() -> {
                        threadId.set(Thread.currentThread().threadId());
                        attempting.countDown();
                        return manager.materialize(fixture.snapshot());
                    });
                    assertTrue(attempting.await(5, TimeUnit.SECONDS));
                    awaitBlocked(threadId.get(), lockOwnerId, Duration.ofSeconds(5));
                    assertEquals(
                            RunWorkspaceException.Code.CAPACITY_EXCEEDED,
                            assertThrows(
                                    RunWorkspaceException.class,
                                    () -> manager.materialize(fixture.snapshot())
                            ).code()
                    );
                }
                try (RunWorkspace ignored = first.get(5, TimeUnit.SECONDS)) {
                    try (RunWorkspace.OperationLease operation = ignored.acquireOperation()) {
                        assertTrue(Files.exists(operation.rootDirectory()));
                    }
                }
            } finally {
                executor.shutdownNow();
            }
        }
    }

    @Test
    void reservesAggregateBytesAtomicallyAcrossConcurrentRuns() throws Exception {
        try (SnapshotFixture firstFixture = fixture(Map.of("a.txt", bytes("1234")));
             SnapshotFixture secondFixture = fixture(Map.of("b.txt", bytes("5678")))) {
            RunWorkspaceProperties properties = properties("aggregate");
            properties.setMaximumConcurrentMaterializations(2);
            properties.setMaximumRunBytes(4);
            properties.setMaximumAggregateBytes(4);
            RunWorkspaceManager manager = new RunWorkspaceManager(properties, archiveProperties());
            ExecutorService executor = Executors.newSingleThreadExecutor();
            CountDownLatch attempting = new CountDownLatch(1);
            AtomicLong threadId = new AtomicLong(-1);
            long lockOwnerId = Thread.currentThread().threadId();
            try {
                Future<RunWorkspace> first;
                synchronized (firstFixture.snapshot()) {
                    first = executor.submit(() -> {
                        threadId.set(Thread.currentThread().threadId());
                        attempting.countDown();
                        return manager.materialize(firstFixture.snapshot());
                    });
                    assertTrue(attempting.await(5, TimeUnit.SECONDS));
                    awaitBlocked(threadId.get(), lockOwnerId, Duration.ofSeconds(5));
                    assertEquals(
                            RunWorkspaceException.Code.LIMIT_EXCEEDED,
                            assertThrows(
                                    RunWorkspaceException.class,
                                    () -> manager.materialize(secondFixture.snapshot())
                            ).code()
                    );
                }
                try (RunWorkspace ignored = first.get(5, TimeUnit.SECONDS)) {
                    try (RunWorkspace.OperationLease operation = ignored.acquireOperation()) {
                        assertTrue(Files.exists(operation.rootDirectory()));
                    }
                }
            } finally {
                executor.shutdownNow();
            }
        }
    }

    @Test
    void rollsBackPartialExtractionAndPreservesCleanupFailureAsSuppressed() throws Exception {
        try (SnapshotFixture fixture = fixture(Map.of(
                "a.txt", bytes("first"),
                "b.txt", bytes("second")
        ));
             SnapshotFixture retryFixture = fixture(Map.of("valid.txt", bytes("valid")))) {
            corruptArchiveContent(fixture.archive(), bytes("second"));
            AtomicLong cleanupCalls = new AtomicLong();
            RunWorkspaceTreeCleaner cleaner = path -> {
                if (cleanupCalls.getAndIncrement() == 0) {
                    throw new IOException("injected cleanup failure");
                }
                RunWorkspace.deleteTreeWithoutFollowingLinks(path);
            };
            RunWorkspaceProperties properties = properties("rollback");
            RunWorkspaceManager manager = new RunWorkspaceManager(
                    properties,
                    archiveProperties(),
                    cleaner
            );
            RunWorkspaceException exception = assertThrows(
                    RunWorkspaceException.class,
                    () -> manager.materialize(fixture.snapshot())
            );
            assertTrue(exception.getSuppressed().length > 0);
            Path staging;
            try (var workspaces = Files.list(properties.getRoot())) {
                staging = workspaces.findFirst().orElseThrow();
            }
            assertArrayEquals(bytes("first"), Files.readAllBytes(staging.resolve("a.txt")));
            try (var partialFiles = Files.list(staging)) {
                assertTrue(partialFiles.anyMatch(path ->
                        path.getFileName().toString().endsWith(".part")));
            }
            try (RunWorkspace recovered = manager.materialize(retryFixture.snapshot())) {
                try (RunWorkspace.OperationLease operation = recovered.acquireOperation()) {
                    assertTrue(Files.exists(operation.rootDirectory()));
                }
            }
            assertDirectoryEmpty(properties.getRoot());
        }
    }

    @Test
    void runtimeRollbackCleanupFailureIsTrackedAndRetriedWithoutLosingReservation()
            throws Exception {
        try (SnapshotFixture failedFixture = fixture(Map.of("failed.txt", bytes("x")));
             SnapshotFixture retryFixture = fixture(Map.of("retry.txt", bytes("y")))) {
            RunWorkspaceProperties properties = properties("runtime-rollback");
            properties.setMaximumRunBytes(1);
            properties.setMaximumAggregateBytes(1);
            AtomicLong cleanupCalls = new AtomicLong();
            IllegalStateException cleanupFailure =
                    new IllegalStateException("injected runtime cleanup failure");
            RunWorkspaceTreeCleaner cleaner = path -> {
                if (cleanupCalls.incrementAndGet() <= 2) {
                    throw cleanupFailure;
                }
                RunWorkspace.deleteTreeWithoutFollowingLinks(path);
            };
            AtomicLong copyCalls = new AtomicLong();
            RunWorkspaceManager.EntryCopier failingCopier =
                    (snapshot, file, destination, maximumBytes, deadlineNanos) -> {
                        if (copyCalls.incrementAndGet() == 1) {
                            throw new IOException("injected extraction failure");
                        }
                        return snapshot.copyEntryTo(
                                file,
                                destination,
                                maximumBytes,
                                deadlineNanos
                        );
                    };
            RunWorkspaceManager manager = new RunWorkspaceManager(
                    properties,
                    archiveProperties(),
                    cleaner,
                    System::nanoTime,
                    failingCopier
            );

            RunWorkspaceException primary = assertThrows(
                    RunWorkspaceException.class,
                    () -> manager.materialize(failedFixture.snapshot())
            );
            assertEquals(RunWorkspaceException.Code.EXTRACTION_FAILED, primary.code());
            assertEquals(1, primary.getSuppressed().length);
            assertEquals(cleanupFailure, primary.getSuppressed()[0]);

            RunWorkspaceException failedRetry = assertThrows(
                    RunWorkspaceException.class,
                    () -> manager.materialize(retryFixture.snapshot())
            );
            assertEquals(RunWorkspaceException.Code.CLEANUP_FAILED, failedRetry.code());
            assertEquals(2, cleanupCalls.get());
            assertEquals(cleanupFailure, failedRetry.getCause());

            try (RunWorkspace workspace = manager.materialize(retryFixture.snapshot())) {
                assertEquals(3, cleanupCalls.get());
                try (RunWorkspace.OperationLease operation = workspace.acquireOperation()) {
                    assertTrue(Files.exists(operation.rootDirectory().resolve("retry.txt")));
                }
                assertEquals(
                        RunWorkspaceException.Code.LIMIT_EXCEEDED,
                        assertThrows(
                                RunWorkspaceException.class,
                                () -> manager.materialize(retryFixture.snapshot())
                        ).code()
                );
            }

            try (RunWorkspace workspace = manager.materialize(retryFixture.snapshot())) {
                try (RunWorkspace.OperationLease operation = workspace.acquireOperation()) {
                    assertTrue(Files.exists(operation.rootDirectory().resolve("retry.txt")));
                }
            }
            assertEquals(5, cleanupCalls.get());
        }
    }

    @Test
    void cleanupIsIdempotentAndRetriesAfterFailure() throws Exception {
        Path root = Files.createDirectory(temporaryDirectory.resolve("cleanup-root"));
        Path workspaceDirectory = Files.createDirectory(root.resolve("run-test"));
        Files.writeString(workspaceDirectory.resolve("data.txt"), "data");
        AtomicLong calls = new AtomicLong();
        RunWorkspaceTreeCleaner cleaner = path -> {
            if (calls.getAndIncrement() == 0) {
                throw new IOException("injected cleanup failure");
            }
            RunWorkspace.deleteTreeWithoutFollowingLinks(path);
        };
        RunWorkspace workspace = new RunWorkspace(
                root,
                workspaceDirectory,
                () -> { },
                cleaner
        );
        assertThrows(IOException.class, workspace::close);
        workspace.close();
        workspace.close();
        assertFalse(Files.exists(workspaceDirectory));
    }

    @Test
    void privateDirectoryIsRemovedWhenPermissionSetupFails() throws Exception {
        IOException permissionFailure = new IOException("injected permission failure");
        AtomicReference<Path> createdDirectory = new AtomicReference<>();
        IOException exception = assertThrows(
                IOException.class,
                () -> RunWorkspaceManager.createPrivateDirectory(
                        temporaryDirectory,
                        directory -> {
                            createdDirectory.set(directory);
                            throw permissionFailure;
                        },
                        RunWorkspaceTreeCleaner.DEFAULT
                )
        );
        assertEquals(permissionFailure, exception);
        assertFalse(Files.exists(createdDirectory.get()));
    }

    @Test
    void privateDirectoryCleanupFailureIsSuppressedOnPermissionFailure() throws Exception {
        IOException permissionFailure = new IOException("injected permission failure");
        IOException cleanupFailure = new IOException("injected cleanup failure");
        AtomicReference<Path> createdDirectory = new AtomicReference<>();
        IOException exception = assertThrows(
                IOException.class,
                () -> RunWorkspaceManager.createPrivateDirectory(
                        temporaryDirectory,
                        directory -> {
                            createdDirectory.set(directory);
                            throw permissionFailure;
                        },
                        directory -> {
                            throw cleanupFailure;
                        }
                )
        );
        assertEquals(permissionFailure, exception);
        assertEquals(1, exception.getSuppressed().length);
        assertEquals(cleanupFailure, exception.getSuppressed()[0]);
        assertTrue(Files.exists(createdDirectory.get()));
        RunWorkspace.deleteTreeWithoutFollowingLinks(createdDirectory.get());
    }

    @Test
    void cleanupDeletesSymlinkItselfWithoutFollowingTarget() throws Exception {
        Path root = Files.createDirectory(temporaryDirectory.resolve("symlink-root"));
        Path outside = Files.writeString(temporaryDirectory.resolve("outside.txt"), "safe");
        Path workspaceDirectory = Files.createDirectory(root.resolve("run-link"));
        Path link = workspaceDirectory.resolve("link.txt");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (IOException | UnsupportedOperationException exception) {
            assumeTrue(false, "Symbolic links are unavailable in this environment");
        }
        try (RunWorkspace workspace = new RunWorkspace(
                root,
                workspaceDirectory,
                () -> { },
                RunWorkspaceTreeCleaner.DEFAULT
        )) {
            workspace.close();
            assertFalse(Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS));
            assertEquals("safe", Files.readString(outside));
        }
    }

    @Test
    void rejectsSymbolicLinkAsConfiguredRoot() throws Exception {
        Path realRoot = Files.createDirectory(temporaryDirectory.resolve("real-root"));
        Path link = temporaryDirectory.resolve("root-link");
        try {
            Files.createSymbolicLink(link, realRoot);
        } catch (IOException | UnsupportedOperationException exception) {
            assumeTrue(false, "Symbolic links are unavailable in this environment");
        }
        try (SnapshotFixture fixture = fixture(Map.of("a.txt", bytes("x")))) {
            RunWorkspaceProperties properties = properties("unused-root");
            properties.setRoot(link);
            assertEquals(
                    RunWorkspaceException.Code.INVALID_CONFIGURATION,
                    assertThrows(
                            RunWorkspaceException.class,
                            () -> new RunWorkspaceManager(properties, archiveProperties())
                                    .materialize(fixture.snapshot())
                    ).code()
            );
        }
    }

    @Test
    void rejectsDuplicatePathWithoutOverwriting() throws Exception {
        byte[] first = bytes("first");
        byte[] second = bytes("other");
        try (SnapshotFixture fixture = fixture(List.of(
                new FileData("same.txt", first),
                new FileData("SAME.txt", second)
        ))) {
            assertEquals(
                    RunWorkspaceException.Code.INVALID_PATH,
                    assertThrows(
                            RunWorkspaceException.class,
                            () -> manager("duplicate").materialize(fixture.snapshot())
                    ).code()
            );
        }
    }

    @Test
    void closingWorkspaceDoesNotCloseSnapshot() throws Exception {
        try (SnapshotFixture fixture = fixture(Map.of("a.txt", bytes("x")))) {
            RunWorkspace workspace = manager("ownership").materialize(fixture.snapshot());
            workspace.close();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            assertEquals(
                    1,
                    fixture.snapshot().copyEntryTo(
                            fixture.files().get(0),
                            output,
                            1,
                            System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                    )
            );
        }
    }

    private void assertInvalidPath(Map<String, byte[]> entries) throws Exception {
        try (SnapshotFixture fixture = fixture(entries)) {
            assertEquals(
                    RunWorkspaceException.Code.INVALID_PATH,
                    assertThrows(
                            RunWorkspaceException.class,
                            () -> manager("invalid-path-" + UUID.randomUUID())
                                    .materialize(fixture.snapshot())
                    ).code()
            );
        }
    }

    private RunWorkspaceManager manager(String name) {
        return new RunWorkspaceManager(properties(name), archiveProperties());
    }

    private RunWorkspaceProperties properties(String name) {
        RunWorkspaceProperties properties = new RunWorkspaceProperties();
        properties.setRoot(temporaryDirectory.resolve(name));
        properties.setMaximumRunBytes(1_000_000);
        properties.setMaximumAggregateBytes(2_000_000);
        properties.setExtractionTimeout(Duration.ofSeconds(10));
        return properties;
    }

    private static SnapshotArchiveProperties archiveProperties() {
        SnapshotArchiveProperties properties = new SnapshotArchiveProperties();
        properties.setMaximumEntryCount(100);
        properties.setMaximumFileBytes(1_000_000);
        properties.setMaximumExpandedBytes(2_000_000);
        return properties;
    }

    private void assertDirectoryEmpty(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        try (var entries = Files.list(directory)) {
            assertEquals(0, entries.count());
        }
    }

    private static void corruptArchiveContent(Path archive, byte[] content) throws IOException {
        byte[] archiveBytes = Files.readAllBytes(archive);
        int offset = indexOf(archiveBytes, content);
        if (offset < 0) {
            throw new IOException("Fixture content not found in ZIP archive");
        }
        archiveBytes[offset] ^= 1;
        Files.write(archive, archiveBytes);
    }

    private static int indexOf(byte[] bytes, byte[] target) {
        for (int start = 0; start <= bytes.length - target.length; start++) {
            int index = 0;
            while (index < target.length && bytes[start + index] == target[index]) {
                index++;
            }
            if (index == target.length) {
                return start;
            }
        }
        return -1;
    }

    private SnapshotFixture fixture(Map<String, byte[]> entries) throws Exception {
        List<FileData> files = entries.entrySet().stream()
                .map(entry -> new FileData(entry.getKey(), entry.getValue()))
                .toList();
        return fixture(files);
    }

    private SnapshotFixture fixture(List<FileData> files) throws Exception {
        Path privateDirectory = Files.createDirectory(
                temporaryDirectory.resolve("snapshot-" + UUID.randomUUID())
        );
        Path archive = privateDirectory.resolve("snapshot.zip");
        Map<String, ZipArchiveEntry> zipEntries = new HashMap<>();
        List<SnapshotFileEntry> manifestFiles = new ArrayList<>();
        ByteArrayOutputStream archiveBytes = new ByteArrayOutputStream();
        try (ZipArchiveOutputStream output = new ZipArchiveOutputStream(archiveBytes)) {
            for (FileData file : files) {
                CRC32 crc = new CRC32();
                crc.update(file.content());
                ZipArchiveEntry entry = new ZipArchiveEntry(file.path());
                entry.setUnixMode(UnixStat.FILE_FLAG | 0644);
                entry.setMethod(ZipEntry.STORED);
                entry.setSize(file.content().length);
                entry.setCompressedSize(file.content().length);
                entry.setCrc(crc.getValue());
                output.putArchiveEntry(entry);
                output.write(file.content());
                output.closeArchiveEntry();
                manifestFiles.add(new SnapshotFileEntry(
                        file.path(),
                        file.content().length,
                        HexFormat.of().formatHex(
                                java.security.MessageDigest.getInstance("SHA-256")
                                        .digest(file.content())
                        )
                ));
            }
        }
        Files.write(archive, archiveBytes.toByteArray());
        ZipFile zipFile = ZipFile.builder().setPath(archive).get();
        Enumeration<ZipArchiveEntry> entriesInZip = zipFile.getEntries();
        while (entriesInZip.hasMoreElements()) {
            ZipArchiveEntry entry = entriesInZip.nextElement();
            zipEntries.put(entry.getName(), entry);
        }
        SnapshotManifest manifest = new SnapshotManifest(COMMIT_SHA, manifestFiles);
        List<SnapshotFileEntry> sortedFiles = manifest.files();
        return new SnapshotFixture(
                new ValidatedSnapshot(
                        manifest,
                        zipFile,
                        zipEntries,
                        archive,
                        privateDirectory,
                        1_000_000
                ),
                sortedFiles,
                archive
        );
    }

    private static byte[] bytes(String value) {
        return value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static void awaitBlocked(long threadId, long expectedLockOwnerId, Duration timeout) {
        ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() - deadline < 0) {
            ThreadInfo info = bean.getThreadInfo(threadId);
            if (info != null
                    && info.getThreadState() == Thread.State.BLOCKED
                    && info.getLockOwnerId() == expectedLockOwnerId) {
                return;
            }
            Thread.onSpinWait();
        }
        ThreadInfo info = bean.getThreadInfo(threadId);
        throw new AssertionError(
                "materialization thread did not block on the snapshot monitor; state="
                        + (info == null ? "TERMINATED" : info.getThreadState())
                        + ", lockOwnerId="
                        + (info == null ? -1 : info.getLockOwnerId())
                        + ", expectedLockOwnerId="
                        + expectedLockOwnerId
        );
    }

    private record FileData(String path, byte[] content) {
    }

    private record SnapshotFixture(
            ValidatedSnapshot snapshot,
            List<SnapshotFileEntry> files,
            Path archive
    ) implements AutoCloseable {

        @Override
        public void close() throws Exception {
            snapshot.close();
        }
    }
}
