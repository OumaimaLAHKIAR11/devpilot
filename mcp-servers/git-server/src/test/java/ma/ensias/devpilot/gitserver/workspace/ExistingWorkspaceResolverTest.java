package ma.ensias.devpilot.gitserver.workspace;

import ma.ensias.devpilot.gitserver.snapshot.SnapshotErrorCode;
import ma.ensias.devpilot.gitserver.snapshot.SnapshotExportException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ExistingWorkspaceResolverTest {

    @TempDir
    Path tempDir;

    private Path workspaceRoot;
    private ExistingWorkspaceResolver resolver;

    @BeforeEach
    void setUp() throws IOException {
        workspaceRoot = tempDir.resolve("workspaces");
        Files.createDirectories(workspaceRoot);
        resolver = new ExistingWorkspaceResolver(workspaceRoot.toString());
    }

    @Test
    void resolvesExistingRepositoryWithoutCreatingWorkspace() throws IOException {
        Path repository = workspaceRoot.resolve("investigation_1/repository");
        Files.createDirectories(repository);
        initializeGitRepository(repository);

        assertEquals(repository.toRealPath(), resolver.resolveRepository("investigation_1"));
    }

    @Test
    void missingWorkspaceIsNotCreated() {
        SnapshotExportException exception = assertThrows(
                SnapshotExportException.class,
                () -> resolver.resolveRepository("missing")
        );

        assertEquals(SnapshotErrorCode.WORKSPACE_NOT_FOUND, exception.errorCode());
        assertFalse(Files.exists(workspaceRoot.resolve("missing")));
    }

    @Test
    void missingRepositoryDoesNotCreateIt() throws IOException {
        Path workspace = Files.createDirectory(workspaceRoot.resolve("existing"));

        SnapshotExportException exception = assertThrows(
                SnapshotExportException.class,
                () -> resolver.resolveRepository("existing")
        );

        assertEquals(SnapshotErrorCode.REPOSITORY_NOT_FOUND, exception.errorCode());
        assertFalse(Files.exists(workspace.resolve("repository")));
    }

    @Test
    void rejectsInvalidWorkspaceIdentifiers() {
        SnapshotExportException exception = assertThrows(
                SnapshotExportException.class,
                () -> resolver.resolveRepository("../outside")
        );

        assertEquals(SnapshotErrorCode.INVALID_REQUEST, exception.errorCode());
    }

    @Test
    void rejectsWorkspaceSymlinks() throws IOException {
        Path external = Files.createDirectory(tempDir.resolve("external"));
        Path link = workspaceRoot.resolve("linked");
        try {
            Files.createSymbolicLink(link, external);
        } catch (UnsupportedOperationException | IOException e) {
            org.junit.jupiter.api.Assumptions.assumeTrue(
                    false,
                    "Symbolic links are unavailable on this platform"
            );
        }

        SnapshotExportException exception = assertThrows(
                SnapshotExportException.class,
                () -> resolver.resolveRepository("linked")
        );
        assertEquals(SnapshotErrorCode.WORKSPACE_NOT_FOUND, exception.errorCode());
    }

    @Test
    void rejectsRepositorySymlinks() throws IOException {
        Path workspace = Files.createDirectory(workspaceRoot.resolve("linked_repo"));
        Path externalRepository = Files.createDirectory(
                tempDir.resolve("external-repository")
        );
        try {
            Files.createSymbolicLink(
                    workspace.resolve("repository"),
                    externalRepository
            );
        } catch (UnsupportedOperationException | IOException e) {
            org.junit.jupiter.api.Assumptions.assumeTrue(
                    false,
                    "Symbolic links are unavailable on this platform"
            );
        }

        SnapshotExportException exception = assertThrows(
                SnapshotExportException.class,
                () -> resolver.resolveRepository("linked_repo")
        );
        assertEquals(SnapshotErrorCode.REPOSITORY_NOT_FOUND, exception.errorCode());
    }

    private static void initializeGitRepository(Path repository) throws IOException {
        runGit(repository, "init", "--quiet");
        runGit(repository, "config", "user.email", "test@example.invalid");
        runGit(repository, "config", "user.name", "Workspace Resolver Test");
        try {
            Files.writeString(repository.resolve("README.md"), "fixture\n");
        } catch (IOException e) {
            throw new IOException("Unable to create Git repository fixture", e);
        }
        runGit(repository, "add", "README.md");
        runGit(repository, "commit", "--quiet", "-m", "initial commit");
    }

    private static void runGit(Path repository, String... arguments)
            throws IOException {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.add("-C");
        command.add(repository.toString());
        command.addAll(List.of(arguments));

        ProcessBuilder processBuilder = new ProcessBuilder(command);
        processBuilder.redirectErrorStream(true);
        Process process = processBuilder.start();
        try {
            byte[] output = process.getInputStream().readAllBytes();
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IOException("Git fixture initialization timed out");
            }
            if (process.exitValue() != 0) {
                throw new IOException(
                        "Git fixture initialization failed: "
                                + new String(output, StandardCharsets.UTF_8)
                );
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new IOException("Git fixture initialization interrupted", e);
        }
    }
}
