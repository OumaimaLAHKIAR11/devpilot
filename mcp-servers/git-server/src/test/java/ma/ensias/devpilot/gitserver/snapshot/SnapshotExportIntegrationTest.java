package ma.ensias.devpilot.gitserver.snapshot;

import ma.ensias.devpilot.gitserver.workspace.ExistingWorkspaceResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;

class SnapshotExportIntegrationTest {

    @TempDir
    Path tempDir;

    private Path workspaceRoot;
    private Path repository;
    private Path temporaryRoot;

    @BeforeEach
    void setUp() throws Exception {
        workspaceRoot = Files.createDirectories(tempDir.resolve("workspaces"));
        repository = Files.createDirectories(
                workspaceRoot.resolve("run_1/repository")
        );
        temporaryRoot = tempDir.resolve("exports");
        git(repository, null, "init", "--quiet");
        git(repository, null, "config", "user.email", "test@example.invalid");
        git(repository, null, "config", "user.name", "Snapshot Test");
    }

    @Test
    void exportsPinnedCommitAndExcludesWorkingTreeChangesAndGitMetadata()
            throws Exception {
        Files.writeString(repository.resolve("README.md"), "version one\n");
        git(repository, null, "add", "README.md");
        git(repository, null, "commit", "-m", "first");
        String pinnedCommit = git(repository, null, "rev-parse", "HEAD").trim();

        Files.writeString(repository.resolve("README.md"), "modified later\n");
        Files.writeString(repository.resolve("untracked.txt"), "not committed\n");
        git(repository, null, "add", "README.md");
        git(repository, null, "commit", "-m", "second");

        SnapshotExporter exporter = exporter(defaultLimits());
        try (PreparedSnapshot snapshot = exporter.prepare("run_1", pinnedCommit)) {
            assertEquals(pinnedCommit, snapshot.manifest().commitSha());
            assertEquals(List.of("README.md"), paths(snapshot.manifest()));
            assertEquals(
                    sha256("version one\n".getBytes(StandardCharsets.UTF_8)),
                    snapshot.manifest().files().getFirst().sha256()
            );

            Map<String, byte[]> archive = readArchive(snapshot);
            assertEquals(
                    "version one\n",
                    new String(archive.get("README.md"), StandardCharsets.UTF_8)
            );
            assertFalse(archive.containsKey("untracked.txt"));
            assertTrue(archive.keySet().stream().noneMatch(path ->
                    path.equals(".git") || path.startsWith(".git/")
            ));
        }
        assertTemporaryRootEmpty();
    }

    @Test
    void manifestOrderIsDeterministic() throws Exception {
        Files.writeString(repository.resolve("z.txt"), "z");
        Files.writeString(repository.resolve("a.txt"), "a");
        git(repository, null, "add", "a.txt", "z.txt");
        git(repository, null, "commit", "-m", "files");
        String commit = git(repository, null, "rev-parse", "HEAD").trim();

        try (PreparedSnapshot snapshot =
                     exporter(defaultLimits()).prepare("run_1", commit)) {
            assertEquals(List.of("a.txt", "z.txt"), paths(snapshot.manifest()));
        }
    }

    @Test
    void rejectsInvalidShaAndNonCommitObjects() throws Exception {
        SnapshotExporter exporter = exporter(defaultLimits());
        SnapshotExportException invalid = assertThrows(
                SnapshotExportException.class,
                () -> exporter.prepare("run_1", "abc")
        );
        assertEquals(SnapshotErrorCode.INVALID_REQUEST, invalid.errorCode());

        Files.writeString(repository.resolve("file.txt"), "blob");
        String blobId = git(
                repository,
                "blob".getBytes(StandardCharsets.UTF_8),
                "hash-object",
                "-w",
                "--stdin"
        ).trim();
        SnapshotExportException notCommit = assertThrows(
                SnapshotExportException.class,
                () -> exporter.prepare("run_1", blobId)
        );
        assertEquals(SnapshotErrorCode.COMMIT_NOT_FOUND, notCommit.errorCode());
    }

    @Test
    void rejectsSymlinkEntries() throws Exception {
        Files.writeString(repository.resolve("target.txt"), "target");
        try {
            Files.createSymbolicLink(
                    repository.resolve("link.txt"),
                    Path.of("target.txt")
            );
        } catch (UnsupportedOperationException | IOException e) {
            org.junit.jupiter.api.Assumptions.assumeTrue(
                    false,
                    "Symbolic links are unavailable on this platform"
            );
        }
        git(repository, null, "add", "target.txt", "link.txt");
        git(repository, null, "commit", "-m", "symlink");
        String symlinkCommit = git(repository, null, "rev-parse", "HEAD").trim();
        SnapshotExportException symlink = assertThrows(
                SnapshotExportException.class,
                () -> exporter(defaultLimits()).prepare("run_1", symlinkCommit)
        );
        assertEquals(SnapshotErrorCode.UNSUPPORTED_ENTRY, symlink.errorCode());
    }

    @Test
    void rejectsGitlinkEntries() throws Exception {
        Files.writeString(repository.resolve("file.txt"), "content");
        git(repository, null, "add", "file.txt");
        git(repository, null, "commit", "-m", "file");
        String commit = git(repository, null, "rev-parse", "HEAD").trim();
        git(repository, null, "update-index", "--add", "--cacheinfo",
                "160000," + commit + ",submodule");
        git(repository, null, "commit", "-m", "gitlink");
        String gitlinkCommit = git(repository, null, "rev-parse", "HEAD").trim();
        SnapshotExportException gitlink = assertThrows(
                SnapshotExportException.class,
                () -> exporter(defaultLimits()).prepare("run_1", gitlinkCommit)
        );
        assertEquals(SnapshotErrorCode.UNSUPPORTED_ENTRY, gitlink.errorCode());
    }

    @Test
    void acceptsExactFileCountAndUncompressedSizeLimits() throws Exception {
        Files.writeString(repository.resolve("a.txt"), "12345");
        Files.writeString(repository.resolve("b.txt"), "67890");
        git(repository, null, "add", "a.txt", "b.txt");
        git(repository, null, "commit", "-m", "exact limits");
        String commit = git(repository, null, "rev-parse", "HEAD").trim();

        try (PreparedSnapshot snapshot = exporter(limits(
                2, 5, 10, 100_000, Duration.ofMinutes(1), 1
        )).prepare("run_1", commit)) {
            assertEquals(2, snapshot.manifest().files().size());
            assertEquals(10, snapshot.manifest().files().stream()
                    .mapToLong(SnapshotFileEntry::sizeBytes)
                    .sum());
        }
    }

    @Test
    void acceptsExactArchiveSizeAndRejectsOneByteLess() throws Exception {
        Files.writeString(repository.resolve("file.txt"), "snapshot data");
        git(repository, null, "add", "file.txt");
        git(repository, null, "commit", "-m", "archive boundary");
        String commit = git(repository, null, "rev-parse", "HEAD").trim();

        byte[] expectedArchive;
        try (PreparedSnapshot baseline =
                     exporter(defaultLimits()).prepare("run_1", commit)) {
            expectedArchive = archiveBytes(baseline);
        }

        try (PreparedSnapshot exact = exporter(limits(
                10,
                100,
                100,
                expectedArchive.length,
                Duration.ofMinutes(1),
                1
        )).prepare("run_1", commit)) {
            assertEquals(expectedArchive.length, archiveBytes(exact).length);
        }

        assertLimitExceeded(exporter(limits(
                10,
                100,
                100,
                expectedArchive.length - 1L,
                Duration.ofMinutes(1),
                1
        )), commit);
        assertTemporaryRootEmpty();
    }

    @Test
    void enforcesFileCountIndividualTotalAndArchiveSizeLimits() throws Exception {
        Files.writeString(repository.resolve("a.txt"), "12345");
        Files.writeString(repository.resolve("b.txt"), "67890");
        git(repository, null, "add", "a.txt", "b.txt");
        git(repository, null, "commit", "-m", "limited files");
        String commit = git(repository, null, "rev-parse", "HEAD").trim();

        assertLimitExceeded(exporter(limits(1, 100, 100, 100_000, Duration.ofMinutes(1), 1)),
                commit);
        assertLimitExceeded(exporter(limits(10, 4, 100, 100_000, Duration.ofMinutes(1), 1)),
                commit);
        assertLimitExceeded(exporter(limits(10, 100, 9, 100_000, Duration.ofMinutes(1), 1)),
                commit);
        assertLimitExceeded(exporter(limits(10, 100, 100, 20, Duration.ofMinutes(1), 1)),
                commit);

        assertTemporaryRootEmpty();
    }

    @Test
    void enforcesExportDeadlineAndConcurrentExportLimit() throws Exception {
        Files.writeString(repository.resolve("file.txt"), "content");
        git(repository, null, "add", "file.txt");
        git(repository, null, "commit", "-m", "file");
        String commit = git(repository, null, "rev-parse", "HEAD").trim();

        SnapshotExportException timeout = assertThrows(
                SnapshotExportException.class,
                () -> exporter(limits(
                        10, 100, 100, 100_000, Duration.ofNanos(1), 1
                )).prepare("run_1", commit)
        );
        assertEquals(SnapshotErrorCode.SNAPSHOT_LIMIT_EXCEEDED, timeout.errorCode());

        SnapshotExporter exporter = exporter(limits(
                10, 100, 100, 100_000, Duration.ofMinutes(1), 1
        ));
        try (PreparedSnapshot ignored = exporter.prepare("run_1", commit)) {
            SnapshotExportException busy = assertThrows(
                    SnapshotExportException.class,
                    () -> exporter.prepare("run_1", commit)
            );
            assertEquals(SnapshotErrorCode.EXPORT_BUSY, busy.errorCode());
        }
    }

    @Test
    void rejectsUnsafeArchivePathsAndCleansTemporaryFilesAfterFailures()
            throws Exception {
        assertThrows(IllegalArgumentException.class, () ->
                new SnapshotFileEntry("../outside", 1, "a".repeat(64))
        );
        assertThrows(IllegalArgumentException.class, () ->
                new SnapshotFileEntry("C:/outside", 1, "a".repeat(64))
        );
        assertThrows(SnapshotExportException.class, () ->
                CommitTreeReader.validateGitPath("../outside")
        );
        assertThrows(SnapshotExportException.class, () ->
                CommitTreeReader.validateGitPath("..\\outside")
        );
        assertThrows(SnapshotExportException.class, () ->
                CommitTreeReader.validateGitPath("C:/outside")
        );

        Files.writeString(repository.resolve("file.txt"), "content");
        git(repository, null, "add", "file.txt");
        git(repository, null, "commit", "-m", "file");
        String commit = git(repository, null, "rev-parse", "HEAD").trim();
        assertLimitExceeded(
                exporter(limits(10, 100, 100, 1, Duration.ofMinutes(1), 1)),
                commit
        );
        assertTemporaryRootEmpty();
    }

    @Test
    void releasesSpoolDirectoryAfterSuccessfulResponse() throws Exception {
        Files.writeString(repository.resolve("file.txt"), "content");
        git(repository, null, "add", "file.txt");
        git(repository, null, "commit", "-m", "file");
        String commit = git(repository, null, "rev-parse", "HEAD").trim();

        PreparedSnapshot snapshot = exporter(defaultLimits()).prepare("run_1", commit);
        snapshot.close();
        assertTemporaryRootEmpty();
    }

    private SnapshotExporter exporter(SnapshotLimits limits) {
        return new SnapshotExporter(
                new ExistingWorkspaceResolver(workspaceRoot.toString()),
                new CommitTreeReader(limits),
                limits,
                new ObjectMapper(),
                temporaryRoot.toString()
        );
    }

    private SnapshotLimits defaultLimits() {
        return limits(100, 100_000, 1_000_000, 1_000_000, Duration.ofMinutes(1), 2);
    }

    private static SnapshotLimits limits(
            int count,
            long fileBytes,
            long totalBytes,
            long archiveBytes,
            Duration duration,
            int concurrency
    ) {
        return new SnapshotLimits(
                count,
                fileBytes,
                totalBytes,
                archiveBytes,
                duration,
                concurrency
        );
    }

    private void assertLimitExceeded(SnapshotExporter exporter, String commit) {
        SnapshotExportException exception = assertThrows(
                SnapshotExportException.class,
                () -> exporter.prepare("run_1", commit)
        );
        assertEquals(SnapshotErrorCode.SNAPSHOT_LIMIT_EXCEEDED, exception.errorCode());
    }

    private void assertTemporaryRootEmpty() throws IOException {
        if (Files.exists(temporaryRoot)) {
            try (var entries = Files.list(temporaryRoot)) {
                assertEquals(0, entries.count());
            }
        }
    }

    private static List<String> paths(SnapshotManifest manifest) {
        return manifest.files().stream().map(SnapshotFileEntry::path).toList();
    }

    private static String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(content)
        );
    }

    private static Map<String, byte[]> readArchive(PreparedSnapshot snapshot)
            throws Exception {
        byte[] archiveBytes = archiveBytes(snapshot);
        Map<String, byte[]> files = new java.util.LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(
                new ByteArrayInputStream(archiveBytes)
        )) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                files.put(entry.getName(), zip.readAllBytes());
            }
        }
        return files;
    }

    private static byte[] archiveBytes(PreparedSnapshot snapshot) throws Exception {
        ByteArrayOutputStream multipart = new ByteArrayOutputStream();
        snapshot.writeMultipart(multipart);
        byte[] response = multipart.toByteArray();
        byte[] boundary = snapshot.boundary().getBytes(StandardCharsets.US_ASCII);
        int firstBoundary = indexOf(response, boundary, 0);
        int secondBoundary = indexOf(
                response,
                boundary,
                firstBoundary + boundary.length
        );
        int zipHeaderStart = indexOf(
                response,
                "\r\n\r\n".getBytes(StandardCharsets.US_ASCII),
                secondBoundary) + 4;
        int archiveEnd = indexOf(response,
                ("\r\n--" + snapshot.boundary() + "--")
                        .getBytes(StandardCharsets.US_ASCII),
                zipHeaderStart);
        return java.util.Arrays.copyOfRange(response, zipHeaderStart, archiveEnd);
    }

    private static int indexOf(byte[] source, byte[] target, int fromIndex) {
        outer:
        for (int i = Math.max(0, fromIndex); i <= source.length - target.length; i++) {
            for (int j = 0; j < target.length; j++) {
                if (source[i + j] != target[j]) {
                    continue outer;
                }
            }
            return i;
        }
        throw new AssertionError("Expected multipart separator not found");
    }

    private static String git(Path repository, byte[] input, String... args)
            throws Exception {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.add("-C");
        command.add(repository.toString());
        command.addAll(List.of(args));

        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(true);
        builder.environment().keySet().removeIf(name -> name.startsWith("GIT_"));
        Process process = builder.start();
        if (input != null) {
            process.getOutputStream().write(input);
        }
        process.getOutputStream().close();
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "git test helper timed out");
        byte[] output = process.getInputStream().readAllBytes();
        assertEquals(0, process.exitValue(), new String(output, StandardCharsets.UTF_8));
        return new String(output, StandardCharsets.UTF_8);
    }
}
