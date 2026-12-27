package ma.ensias.devpilot.gitserver.snapshot;

import ma.ensias.devpilot.gitserver.workspace.ExistingWorkspaceResolver;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@Component
public class SnapshotExporter {

    private final ExistingWorkspaceResolver workspaceResolver;
    private final CommitTreeReader commitTreeReader;
    private final SnapshotLimits limits;
    private final Path configuredTemporaryRoot;
    private final ObjectMapper objectMapper;
    private final Semaphore concurrentExports;

    public SnapshotExporter(
            ExistingWorkspaceResolver workspaceResolver,
            CommitTreeReader commitTreeReader,
            SnapshotLimits limits,
            ObjectMapper objectMapper,
            @Value("${devpilot.snapshot.temporary-directory:${java.io.tmpdir}/devpilot-snapshot-exports}")
            String temporaryDirectory
    ) {
        this.workspaceResolver = workspaceResolver;
        this.commitTreeReader = commitTreeReader;
        this.limits = limits;
        this.objectMapper = objectMapper;
        this.configuredTemporaryRoot = Path.of(temporaryDirectory)
                .toAbsolutePath()
                .normalize();
        this.concurrentExports = new Semaphore(
                limits.maximumConcurrentExports(),
                true
        );
    }

    public PreparedSnapshot prepare(String workspaceId, String commitSha) {
        if (!concurrentExports.tryAcquire()) {
            throw new SnapshotExportException(SnapshotErrorCode.EXPORT_BUSY);
        }

        Path temporaryRoot = null;
        Path temporaryDirectory = null;
        boolean transferredPermit = false;
        Instant deadline = Instant.now().plus(limits.maximumExportDuration());

        try {
            Path repository = workspaceResolver.resolveRepository(workspaceId);
            temporaryRoot = prepareTemporaryRoot();
            temporaryDirectory = Files.createTempDirectory(
                    temporaryRoot,
                    "snapshot-"
            );
            restrictPermissions(temporaryDirectory);

            CommitTreeReader.CommitSnapshot commit =
                    commitTreeReader.read(repository, commitSha, deadline);
            Path archive = temporaryDirectory.resolve("snapshot.zip");
            List<SnapshotFileEntry> manifestEntries = createArchive(
                    repository,
                    commit.objects(),
                    archive,
                    deadline
            );

            SnapshotManifest manifest = new SnapshotManifest(
                    commit.commitSha(),
                    manifestEntries
            );
            byte[] manifestJson = objectMapper.writeValueAsBytes(manifest);

            PreparedSnapshot prepared = new PreparedSnapshot(
                    temporaryRoot,
                    temporaryDirectory,
                    archive,
                    Files.size(archive),
                    manifestJson,
                    manifest,
                    deadline,
                    concurrentExports::release
            );
            transferredPermit = true;
            return prepared;
        } catch (SnapshotExportException e) {
            cleanupAfterFailure(temporaryRoot, temporaryDirectory, e);
            throw e;
        } catch (IOException e) {
            SnapshotExportException failure = new SnapshotExportException(
                    SnapshotErrorCode.EXPORT_FAILED,
                    e
            );
            cleanupAfterFailure(temporaryRoot, temporaryDirectory, failure);
            throw failure;
        } catch (RuntimeException e) {
            cleanupAfterFailure(temporaryRoot, temporaryDirectory, e);
            throw e;
        } finally {
            if (!transferredPermit) {
                concurrentExports.release();
            }
        }
    }

    private List<SnapshotFileEntry> createArchive(
            Path repository,
            List<CommitTreeReader.TreeObject> objects,
            Path archive,
            Instant deadline
    ) throws IOException {
        long[] totalBytes = {0};
        List<SnapshotFileEntry> manifestEntries =
                new ArrayList<>(objects.size());

        try (OutputStream fileOutput = Files.newOutputStream(archive);
             LimitedOutputStream limitedOutput = new LimitedOutputStream(
                     fileOutput,
                     limits.maximumArchiveSizeBytes()
             );
             ZipOutputStream zip = new ZipOutputStream(limitedOutput)) {
            for (CommitTreeReader.TreeObject object : objects) {
                checkDeadline(deadline);
                MessageDigest digest = sha256();
                ZipEntry zipEntry = new ZipEntry(object.path());
                zipEntry.setTime(0L);
                zip.putNextEntry(zipEntry);

                CountingDigestOutputStream contentOutput =
                        new CountingDigestOutputStream(zip, digest, totalBytes);
                commitTreeReader.streamBlob(
                        repository,
                        object,
                        contentOutput,
                        deadline
                );
                zip.closeEntry();

                if (contentOutput.count() != object.sizeBytes()) {
                    throw new SnapshotExportException(
                            SnapshotErrorCode.EXPORT_FAILED
                    );
                }
                manifestEntries.add(new SnapshotFileEntry(
                        object.path(),
                        contentOutput.count(),
                        HexFormat.of().formatHex(digest.digest())
                ));
            }
        } catch (SnapshotLimitIOException e) {
            throw new SnapshotExportException(
                    SnapshotErrorCode.SNAPSHOT_LIMIT_EXCEEDED,
                    e
            );
        }
        return List.copyOf(manifestEntries);
    }

    private Path prepareTemporaryRoot() throws IOException {
        Files.createDirectories(configuredTemporaryRoot);
        Path root = configuredTemporaryRoot.toRealPath();
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Temporary root is not a directory");
        }
        return root;
    }

    private static void restrictPermissions(Path directory) throws IOException {
        try {
            Files.setPosixFilePermissions(
                    directory,
                    Set.of(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.OWNER_EXECUTE
                    )
            );
        } catch (UnsupportedOperationException ignored) {
            // The temporary directory inherits platform-specific defaults.
        }
    }

    private static void cleanupAfterFailure(
            Path root,
            Path directory,
            RuntimeException failure
    ) {
        if (root == null || directory == null) {
            return;
        }
        try {
            deleteOwnedDirectory(root, directory);
        } catch (IOException cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
        }
    }

    static void deleteOwnedDirectory(Path root, Path directory) throws IOException {
        Path realRoot = root.toRealPath();
        if (!directory.normalize().getParent().equals(realRoot)
                || Files.isSymbolicLink(directory)
                || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Temporary export directory is not owned");
        }

        Files.walkFileTree(directory, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(
                    Path file,
                    BasicFileAttributes attributes
            ) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(
                    Path dir,
                    IOException exception
            ) throws IOException {
                if (exception != null) {
                    throw exception;
                }
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private void checkDeadline(Instant deadline) {
        if (Instant.now().isAfter(deadline)) {
            throw new SnapshotExportException(
                    SnapshotErrorCode.SNAPSHOT_LIMIT_EXCEEDED
            );
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private final class CountingDigestOutputStream extends FilterOutputStream {
        private final MessageDigest digest;
        private final long[] totalBytes;
        private long count;

        private CountingDigestOutputStream(
                OutputStream output,
                MessageDigest digest,
                long[] totalBytes
        ) {
            super(output);
            this.digest = digest;
            this.totalBytes = totalBytes;
        }

        @Override
        public void write(int value) throws IOException {
            checkCapacity(1);
            out.write(value);
            digest.update((byte) value);
            count++;
            totalBytes[0]++;
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            checkCapacity(length);
            out.write(bytes, offset, length);
            digest.update(bytes, offset, length);
            count += length;
            totalBytes[0] += length;
        }

        private void checkCapacity(int length) throws IOException {
            if (length < 0
                    || length > limits.maximumFileSizeBytes() - count
                    || length > limits.maximumTotalSizeBytes() - totalBytes[0]) {
                throw new SnapshotLimitIOException();
            }
        }

        private long count() {
            return count;
        }
    }

    private static final class LimitedOutputStream extends FilterOutputStream {
        private final long maximumBytes;
        private long count;

        private LimitedOutputStream(OutputStream output, long maximumBytes) {
            super(output);
            this.maximumBytes = maximumBytes;
        }

        @Override
        public void write(int value) throws IOException {
            reserve(1);
            out.write(value);
            count++;
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            reserve(length);
            out.write(bytes, offset, length);
            count += length;
        }

        private void reserve(int length) throws IOException {
            if (length < 0 || length > maximumBytes - count) {
                throw new SnapshotLimitIOException();
            }
        }
    }
}
