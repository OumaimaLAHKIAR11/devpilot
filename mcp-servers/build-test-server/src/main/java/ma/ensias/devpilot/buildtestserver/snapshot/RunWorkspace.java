package ma.ensias.devpilot.buildtestserver.snapshot;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

public final class RunWorkspace implements AutoCloseable {

    private final Path trustedRoot;
    private final Path rootDirectory;
    private final Runnable releaseReservation;
    private final RunWorkspaceTreeCleaner treeCleaner;
    private final long closeWaitTimeoutNanos;
    private final ReentrantLock gate = new ReentrantLock();
    private final Condition stateChanged = gate.newCondition();
    private LifecycleState state = LifecycleState.OPEN;
    private Thread operationOwner;
    private boolean cleanupInProgress;
    private boolean reservationReleased;

    RunWorkspace(
            Path trustedRoot,
            Path rootDirectory,
            Runnable releaseReservation,
            RunWorkspaceTreeCleaner treeCleaner
    ) {
        this(
                trustedRoot,
                rootDirectory,
                releaseReservation,
                treeCleaner,
                Duration.ofMinutes(5)
        );
    }

    RunWorkspace(
            Path trustedRoot,
            Path rootDirectory,
            Runnable releaseReservation,
            RunWorkspaceTreeCleaner treeCleaner,
            Duration closeWaitTimeout
    ) {
        this.trustedRoot = Objects.requireNonNull(trustedRoot, "trusted root is required");
        this.rootDirectory = Objects.requireNonNull(rootDirectory, "workspace root is required");
        this.releaseReservation = Objects.requireNonNull(
                releaseReservation,
                "reservation release action is required"
        );
        this.treeCleaner = Objects.requireNonNull(treeCleaner, "tree cleaner is required");
        Objects.requireNonNull(closeWaitTimeout, "close wait timeout is required");
        if (closeWaitTimeout.isZero() || closeWaitTimeout.isNegative()) {
            throw new IllegalArgumentException("close wait timeout must be positive");
        }
        try {
            this.closeWaitTimeoutNanos = closeWaitTimeout.toNanos();
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("close wait timeout is too large", exception);
        }
    }

    public OperationLease acquireOperation() throws RunWorkspaceException {
        gate.lock();
        try {
            if (state != LifecycleState.OPEN) {
                throw new RunWorkspaceException(
                        RunWorkspaceException.Code.WORKSPACE_CLOSING
                );
            }
            if (operationOwner != null) {
                throw new RunWorkspaceException(
                        RunWorkspaceException.Code.OPERATION_IN_PROGRESS
                );
            }
            operationOwner = Thread.currentThread();
            return new WorkspaceOperationLease(operationOwner);
        } finally {
            gate.unlock();
        }
    }

    @Override
    public void close() throws IOException {
        gate.lock();
        try {
            if (operationOwner == Thread.currentThread()) {
                throw new RunWorkspaceException(
                        RunWorkspaceException.Code.OPERATION_IN_PROGRESS
                );
            }
            if (state == LifecycleState.CLOSED) {
                return;
            }
            if (state == LifecycleState.OPEN) {
                state = LifecycleState.CLOSING;
                stateChanged.signalAll();
            }

            long remainingNanos = closeWaitTimeoutNanos;
            while (operationOwner != null || cleanupInProgress) {
                if (remainingNanos <= 0) {
                    throw new RunWorkspaceException(
                            RunWorkspaceException.Code.CLOSE_WAIT_TIMED_OUT
                    );
                }
                try {
                    remainingNanos = stateChanged.awaitNanos(remainingNanos);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new RunWorkspaceException(
                            RunWorkspaceException.Code.OPERATION_INTERRUPTED,
                            exception
                    );
                }
                if (state == LifecycleState.CLOSED) {
                    return;
                }
            }

            cleanupInProgress = true;
        } finally {
            gate.unlock();
        }

        try {
            Path normalizedRoot = trustedRoot.toAbsolutePath().normalize();
            Path normalizedWorkspace = rootDirectory.toAbsolutePath().normalize();
            if (!normalizedRoot.equals(normalizedWorkspace.getParent())
                    || normalizedWorkspace.equals(normalizedRoot)
                    || !normalizedWorkspace.getFileName().toString().startsWith("run-")) {
                throw new IOException("Run workspace is outside its owned root");
            }
            treeCleaner.delete(normalizedWorkspace);
            if (!reservationReleased) {
                releaseReservation.run();
                gate.lock();
                try {
                    reservationReleased = true;
                } finally {
                    gate.unlock();
                }
            }
        } catch (IOException | RuntimeException exception) {
            completeCleanup(LifecycleState.CLEANUP_FAILED);
            throw new RunWorkspaceException(
                    RunWorkspaceException.Code.CLEANUP_FAILED,
                    exception
            );
        } catch (Error error) {
            completeCleanup(LifecycleState.CLEANUP_FAILED);
            throw error;
        }
        completeCleanup(LifecycleState.CLOSED);
    }

    private void completeCleanup(LifecycleState finalState) {
        gate.lock();
        try {
            state = finalState;
            cleanupInProgress = false;
            stateChanged.signalAll();
        } finally {
            gate.unlock();
        }
    }

    public interface OperationLease extends AutoCloseable {
        Path rootDirectory();

        @Override
        void close();
    }

    private final class WorkspaceOperationLease implements OperationLease {
        private final Thread owner;
        private boolean released;

        private WorkspaceOperationLease(Thread owner) {
            this.owner = owner;
        }

        @Override
        public Path rootDirectory() {
            gate.lock();
            try {
                if (Thread.currentThread() != owner || released
                        || operationOwner != owner) {
                    throw new IllegalStateException("Workspace operation lease is not active");
                }
                return rootDirectory;
            } finally {
                gate.unlock();
            }
        }

        @Override
        public void close() {
            if (Thread.currentThread() != owner) {
                throw new IllegalStateException(
                        "Workspace operation lease must be closed by its owner"
                );
            }
            gate.lock();
            try {
                if (released) {
                    return;
                }
                if (operationOwner != owner) {
                    throw new IllegalStateException("Workspace operation lease is not active");
                }
                released = true;
                operationOwner = null;
                stateChanged.signalAll();
            } finally {
                gate.unlock();
            }
        }
    }

    private enum LifecycleState {
        OPEN,
        CLOSING,
        CLEANUP_FAILED,
        CLOSED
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
