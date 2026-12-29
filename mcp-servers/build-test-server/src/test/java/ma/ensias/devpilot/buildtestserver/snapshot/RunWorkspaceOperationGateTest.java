package ma.ensias.devpilot.buildtestserver.snapshot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunWorkspaceOperationGateTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void acquiresOneLeaseAndRejectsConcurrentAcquisition() throws Exception {
        RunWorkspace workspace = workspace(Duration.ofSeconds(1), () -> { }, null);
        try (RunWorkspace.OperationLease operation = workspace.acquireOperation()) {
            assertTrue(Files.isDirectory(operation.rootDirectory()));
            assertEquals(
                    RunWorkspaceException.Code.OPERATION_IN_PROGRESS,
                    assertThrows(
                            RunWorkspaceException.class,
                            workspace::acquireOperation
                    ).code()
            );
        } finally {
            workspace.close();
        }
    }

    @Test
    void closeWaitsForActiveLeaseAndRejectsNewOperations() throws Exception {
        AtomicInteger cleanupCalls = new AtomicInteger();
        RunWorkspace workspace = workspace(Duration.ofSeconds(5), () -> { }, path -> {
            cleanupCalls.incrementAndGet();
            RunWorkspace.deleteTreeWithoutFollowingLinks(path);
        });
        ExecutorService executor = Executors.newSingleThreadExecutor();
        AtomicReference<Thread> closeThread = new AtomicReference<>();
        CountDownLatch closeStarted = new CountDownLatch(1);
        RunWorkspace.OperationLease operation = workspace.acquireOperation();
        try {
            Future<?> close = executor.submit(() -> {
                closeThread.set(Thread.currentThread());
                closeStarted.countDown();
                workspace.close();
                return null;
            });
            assertTrue(closeStarted.await(5, TimeUnit.SECONDS));
            awaitTimedWaiting(closeThread.get(), Duration.ofSeconds(5));
            assertEquals(
                    RunWorkspaceException.Code.WORKSPACE_CLOSING,
                    assertThrows(
                            RunWorkspaceException.class,
                            workspace::acquireOperation
                    ).code()
            );
            assertTrue(Files.exists(operation.rootDirectory()));
            operation.close();
            close.get(5, TimeUnit.SECONDS);
            assertEquals(1, cleanupCalls.get());
        } finally {
            operation.close();
            executor.shutdownNow();
        }
    }

    @Test
    void leaseIsReleasedWhenOperationThrows() throws Exception {
        RunWorkspace workspace = workspace(Duration.ofSeconds(1), () -> { }, null);
        try {
            assertThrows(
                    IllegalStateException.class,
                    () -> {
                        try (RunWorkspace.OperationLease ignored = workspace.acquireOperation()) {
                            throw new IllegalStateException("operation failure");
                        }
                    }
            );
            try (RunWorkspace.OperationLease ignored = workspace.acquireOperation()) {
                assertTrue(Files.exists(ignored.rootDirectory()));
            }
        } finally {
            workspace.close();
        }
    }

    @Test
    void closeTimeoutKeepsWorkspaceClosingAndLaterCloseCanRetry() throws Exception {
        AtomicInteger cleanupCalls = new AtomicInteger();
        RunWorkspace workspace = workspace(Duration.ofMillis(30), () -> { }, path -> {
            cleanupCalls.incrementAndGet();
            RunWorkspace.deleteTreeWithoutFollowingLinks(path);
        });
        RunWorkspace.OperationLease operation = workspace.acquireOperation();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<RunWorkspaceException.Code> close = executor.submit(() -> {
                try {
                    workspace.close();
                    return null;
                } catch (RunWorkspaceException exception) {
                    return exception.code();
                }
            });
            assertEquals(
                    RunWorkspaceException.Code.CLOSE_WAIT_TIMED_OUT,
                    close.get(5, TimeUnit.SECONDS)
            );
            assertEquals(
                    RunWorkspaceException.Code.WORKSPACE_CLOSING,
                    assertThrows(
                            RunWorkspaceException.class,
                            workspace::acquireOperation
                    ).code()
            );
            assertTrue(Files.exists(operation.rootDirectory()));
        } finally {
            operation.close();
            executor.shutdownNow();
        }
        workspace.close();
        assertEquals(1, cleanupCalls.get());
    }

    @Test
    void concurrentCloseCallsRunCleanupOnlyOnce() throws Exception {
        CountDownLatch cleanupEntered = new CountDownLatch(1);
        CountDownLatch allowCleanup = new CountDownLatch(1);
        AtomicInteger cleanupCalls = new AtomicInteger();
        RunWorkspaceTreeCleaner cleaner = path -> {
            cleanupCalls.incrementAndGet();
            cleanupEntered.countDown();
            try {
                if (!allowCleanup.await(5, TimeUnit.SECONDS)) {
                    throw new IOException("timed out waiting to finish test cleanup");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IOException("test cleanup was interrupted", exception);
            }
            RunWorkspace.deleteTreeWithoutFollowingLinks(path);
        };
        RunWorkspace workspace = workspace(Duration.ofSeconds(5), () -> { }, cleaner);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch secondCloseStarted = new CountDownLatch(1);
        AtomicReference<Thread> secondCloseThread = new AtomicReference<>();
        try {
            Future<?> first = executor.submit(() -> {
                workspace.close();
                return null;
            });
            assertTrue(cleanupEntered.await(5, TimeUnit.SECONDS));
            Future<?> second = executor.submit(() -> {
                secondCloseThread.set(Thread.currentThread());
                secondCloseStarted.countDown();
                workspace.close();
                return null;
            });
            assertTrue(secondCloseStarted.await(5, TimeUnit.SECONDS));
            awaitTimedWaiting(secondCloseThread.get(), Duration.ofSeconds(5));
            allowCleanup.countDown();
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
            assertEquals(1, cleanupCalls.get());
        } finally {
            allowCleanup.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void cleanupFailureCanBeRetried() throws Exception {
        AtomicInteger cleanupCalls = new AtomicInteger();
        RunWorkspaceTreeCleaner cleaner = path -> {
            if (cleanupCalls.getAndIncrement() == 0) {
                throw new IOException("injected cleanup failure");
            }
            RunWorkspace.deleteTreeWithoutFollowingLinks(path);
        };
        RunWorkspace workspace = workspace(Duration.ofSeconds(1), () -> { }, cleaner);

        assertEquals(
                RunWorkspaceException.Code.CLEANUP_FAILED,
                assertThrows(RunWorkspaceException.class, workspace::close).code()
        );
        assertEquals(
                RunWorkspaceException.Code.WORKSPACE_CLOSING,
                assertThrows(
                        RunWorkspaceException.class,
                        workspace::acquireOperation
                ).code()
        );
        workspace.close();
        workspace.close();
        assertEquals(2, cleanupCalls.get());
    }

    @Test
    void closeFromActiveLeaseOwnerIsRejectedWithoutChangingLifecycle() throws Exception {
        RunWorkspace workspace = workspace(Duration.ofSeconds(1), () -> { }, null);
        try (RunWorkspace.OperationLease operation = workspace.acquireOperation()) {
            assertEquals(
                    RunWorkspaceException.Code.OPERATION_IN_PROGRESS,
                    assertThrows(RunWorkspaceException.class, workspace::close).code()
            );
            assertTrue(Files.exists(operation.rootDirectory()));
        }
        try (RunWorkspace.OperationLease ignored = workspace.acquireOperation()) {
            assertTrue(Files.exists(ignored.rootDirectory()));
        } finally {
            workspace.close();
        }
    }

    @Test
    void interruptedCloseWaitPreservesInterruptStatus() throws Exception {
        RunWorkspace workspace = workspace(Duration.ofSeconds(5), () -> { }, null);
        RunWorkspace.OperationLease operation = workspace.acquireOperation();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        AtomicReference<Thread> closeThread = new AtomicReference<>();
        CountDownLatch closeStarted = new CountDownLatch(1);
        try {
            Future<Boolean> close = executor.submit(() -> {
                closeThread.set(Thread.currentThread());
                closeStarted.countDown();
                try {
                    workspace.close();
                    return false;
                } catch (RunWorkspaceException exception) {
                    return exception.code()
                            == RunWorkspaceException.Code.OPERATION_INTERRUPTED
                            && Thread.currentThread().isInterrupted();
                }
            });
            assertTrue(closeStarted.await(5, TimeUnit.SECONDS));
            awaitTimedWaiting(closeThread.get(), Duration.ofSeconds(5));
            closeThread.get().interrupt();
            assertTrue(close.get(5, TimeUnit.SECONDS));
            assertEquals(
                    RunWorkspaceException.Code.WORKSPACE_CLOSING,
                    assertThrows(
                            RunWorkspaceException.class,
                            workspace::acquireOperation
                    ).code()
            );
        } finally {
            operation.close();
            executor.shutdownNow();
        }
        workspace.close();
    }

    @Test
    void successfulCloseReleasesReservationExactlyOnce() throws Exception {
        AtomicInteger releases = new AtomicInteger();
        RunWorkspace workspace = workspace(
                Duration.ofSeconds(1),
                releases::incrementAndGet,
                null
        );

        workspace.close();
        workspace.close();
        assertEquals(1, releases.get());
    }

    @Test
    void operationLeaseIsThreadAffine() throws Exception {
        RunWorkspace workspace = workspace(Duration.ofSeconds(1), () -> { }, null);
        RunWorkspace.OperationLease operation = workspace.acquireOperation();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> otherThreadRejected = executor.submit(() -> {
                boolean rootRejected = false;
                try {
                    operation.rootDirectory();
                } catch (IllegalStateException expected) {
                    rootRejected = true;
                }
                try {
                    operation.close();
                    return false;
                } catch (IllegalStateException expected) {
                    return rootRejected;
                }
            });
            assertTrue(otherThreadRejected.get(5, TimeUnit.SECONDS));
        } finally {
            operation.close();
            executor.shutdownNow();
            workspace.close();
        }
    }

    @Test
    void operationCloseTimeoutDefaultsToFiveMinutes() {
        assertEquals(
                Duration.ofMinutes(5),
                new RunWorkspaceProperties().getOperationCloseWaitTimeout()
        );
    }

    private RunWorkspace workspace(
            Duration closeWaitTimeout,
            Runnable releaseReservation,
            RunWorkspaceTreeCleaner cleaner
    ) throws IOException {
        Path root = Files.createTempDirectory(temporaryDirectory, "root-");
        Path directory = Files.createDirectory(root.resolve("run-test"));
        return new RunWorkspace(
                root,
                directory,
                releaseReservation,
                cleaner == null ? RunWorkspaceTreeCleaner.DEFAULT : cleaner,
                closeWaitTimeout
        );
    }

    private static void awaitTimedWaiting(Thread thread, Duration timeout)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (thread.getState() != Thread.State.TIMED_WAITING
                && System.nanoTime() - deadline < 0) {
            Thread.yield();
        }
        assertEquals(Thread.State.TIMED_WAITING, thread.getState());
    }
}
