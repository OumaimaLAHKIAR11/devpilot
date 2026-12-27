package ma.ensias.devpilot.buildtestserver.snapshot;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;

public final class RunWorkspace implements AutoCloseable {

    private final Path trustedRoot;
    private final Path rootDirectory;
    private final Runnable releaseReservation;
    private final RunWorkspaceTreeCleaner treeCleaner;
    private boolean closed;

    RunWorkspace(
            Path trustedRoot,
            Path rootDirectory,
            Runnable releaseReservation,
            RunWorkspaceTreeCleaner treeCleaner
    ) {
        this.trustedRoot = Objects.requireNonNull(trustedRoot, "trusted root is required");
        this.rootDirectory = Objects.requireNonNull(
                rootDirectory,
                "workspace root is required"
        );
        this.releaseReservation = Objects.requireNonNull(
                releaseReservation,
                "reservation release action is required"
        );
        this.treeCleaner = Objects.requireNonNull(treeCleaner, "tree cleaner is required");
    }

    public Path rootDirectory() {
        return rootDirectory;
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        Path normalizedRoot = trustedRoot.toAbsolutePath().normalize();
        Path normalizedWorkspace = rootDirectory.toAbsolutePath().normalize();
        if (!normalizedRoot.equals(normalizedWorkspace.getParent())
                || normalizedWorkspace.equals(normalizedRoot)
                || !normalizedWorkspace.getFileName().toString().startsWith("run-")) {
            throw new IOException("Run workspace is outside its owned root");
        }

        try {
            treeCleaner.delete(normalizedWorkspace);
        } catch (IOException exception) {
            throw new RunWorkspaceException(
                    RunWorkspaceException.Code.CLEANUP_FAILED,
                    exception
            );
        }
        releaseReservation.run();
        closed = true;
    }

    static void deleteTreeWithoutFollowingLinks(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(
                    Path file,
                    BasicFileAttributes attributes
            ) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exception)
                    throws IOException {
                if (Files.isSymbolicLink(file)) {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }
                throw exception;
            }

            @Override
            public FileVisitResult postVisitDirectory(
                    Path directory,
                    IOException exception
            ) throws IOException {
                if (exception != null) {
                    throw exception;
                }
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
