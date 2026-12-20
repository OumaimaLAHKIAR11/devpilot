package ma.ensias.devpilot.buildtestserver.snapshot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

public final class WorkspaceSnapshot implements AutoCloseable {

    private final SnapshotManifest manifest;
    private final Path temporaryDirectory;
    private final Path archive;
    private final long archiveSizeBytes;
    private boolean closed;

    WorkspaceSnapshot(
            SnapshotManifest manifest,
            Path temporaryDirectory,
            Path archive,
            long archiveSizeBytes
    ) {
        this.manifest = Objects.requireNonNull(manifest, "manifest is required");
        this.temporaryDirectory = Objects.requireNonNull(
                temporaryDirectory,
                "temporary directory is required"
        );
        this.archive = Objects.requireNonNull(archive, "archive is required");
        if (archiveSizeBytes < 0) {
            throw new IllegalArgumentException("archive size cannot be negative");
        }
        this.archiveSizeBytes = archiveSizeBytes;
    }

    public SnapshotManifest manifest() {
        return manifest;
    }

    public long archiveSizeBytes() {
        return archiveSizeBytes;
    }

    synchronized Path archivePath() {
        if (closed) {
            throw new IllegalStateException("Snapshot is closed");
        }
        return archive;
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }

        IOException failure = null;
        try {
            Files.deleteIfExists(archive);
        } catch (IOException exception) {
            failure = exception;
        }
        try {
            Files.deleteIfExists(temporaryDirectory);
        } catch (IOException exception) {
            if (failure == null) {
                failure = exception;
            } else {
                failure.addSuppressed(exception);
            }
        }
        if (failure != null) {
            throw failure;
        }
        closed = true;
    }
}
