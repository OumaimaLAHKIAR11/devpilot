package ma.ensias.devpilot.buildtestserver.snapshot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkspaceSnapshotTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void successfulCloseCanBeRepeated() throws Exception {
        Path ownedDirectory = Files.createDirectory(
                temporaryDirectory.resolve("snapshot-owned")
        );
        Path archive = Files.createFile(ownedDirectory.resolve("snapshot.zip"));
        WorkspaceSnapshot snapshot = snapshot(ownedDirectory, archive);

        snapshot.close();
        snapshot.close();

        assertFalse(Files.exists(archive));
        assertFalse(Files.exists(ownedDirectory));
    }

    @Test
    void failedPartialCleanupCanBeRetriedWithoutDeletingUnrelatedFiles()
            throws Exception {
        Path ownedDirectory = Files.createDirectory(
                temporaryDirectory.resolve("snapshot-owned")
        );
        Path archive = Files.createFile(ownedDirectory.resolve("snapshot.zip"));
        Path unrelated = Files.createFile(ownedDirectory.resolve("keep.txt"));
        WorkspaceSnapshot snapshot = snapshot(ownedDirectory, archive);

        assertThrows(IOException.class, snapshot::close);

        assertFalse(Files.exists(archive));
        assertTrue(Files.exists(unrelated));
        assertTrue(Files.exists(ownedDirectory));

        Files.delete(unrelated);
        snapshot.close();
        snapshot.close();

        assertFalse(Files.exists(ownedDirectory));
    }

    private static WorkspaceSnapshot snapshot(Path directory, Path archive) {
        return new WorkspaceSnapshot(
                new SnapshotManifest("a".repeat(40), List.of()),
                directory,
                archive,
                0
        );
    }
}
