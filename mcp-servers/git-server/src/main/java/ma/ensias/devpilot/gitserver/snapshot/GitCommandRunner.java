package ma.ensias.devpilot.gitserver.snapshot;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class GitCommandRunner {

    private static final int MAX_ERROR_OUTPUT_BYTES = 16 * 1024;

    GitCommandRunner() {
    }

    CommandOutput execute(
            Path repository,
            List<String> arguments,
            byte[] standardInput,
            int maximumOutputBytes,
            Instant deadline
    ) {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.add("-c");
        command.add("core.quotepath=false");
        command.add("--no-replace-objects");
        command.add("-C");
        command.add(repository.toString());
        command.addAll(arguments);

        Process process;
        try {
            ProcessBuilder processBuilder = new ProcessBuilder(command);
            removeGitEnvironmentOverrides(processBuilder.environment());
            processBuilder.environment().put("GIT_OPTIONAL_LOCKS", "0");
            processBuilder.environment().put("GIT_TERMINAL_PROMPT", "0");
            process = processBuilder.start();
        } catch (IOException e) {
            throw new SnapshotExportException(
                    SnapshotErrorCode.REPOSITORY_NOT_FOUND,
                    e
            );
        }

        CompletableFuture<CapturedOutput> stdout =
                CompletableFuture.supplyAsync(
                        () -> capture(process.getInputStream(), maximumOutputBytes)
                );
        CompletableFuture<CapturedOutput> stderr =
                CompletableFuture.supplyAsync(
                        () -> capture(process.getErrorStream(), MAX_ERROR_OUTPUT_BYTES)
                );
        CompletableFuture<Void> input = CompletableFuture.runAsync(() -> {
            try (OutputStream stream = process.getOutputStream()) {
                if (standardInput != null) {
                    stream.write(standardInput);
                }
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });

        try {
            if (!process.waitFor(remainingMillis(deadline), TimeUnit.MILLISECONDS)) {
                terminate(process);
                throw new SnapshotExportException(
                        SnapshotErrorCode.SNAPSHOT_LIMIT_EXCEEDED
                );
            }

            CapturedOutput result = stdout.get();
            stderr.get();
            input.get();

            if (result.exceededLimit()) {
                throw new SnapshotExportException(
                        SnapshotErrorCode.SNAPSHOT_LIMIT_EXCEEDED
                );
            }

            return new CommandOutput(result.bytes(), process.exitValue());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            terminate(process);
            throw new SnapshotExportException(
                    SnapshotErrorCode.EXPORT_FAILED,
                    e
            );
        } catch (ExecutionException e) {
            terminate(process);
            throw new SnapshotExportException(
                    SnapshotErrorCode.EXPORT_FAILED,
                    e.getCause()
            );
        } finally {
            if (process.isAlive()) {
                terminate(process);
            }
        }
    }

    void streamBlob(
            Path repository,
            String objectId,
            long expectedSize,
            OutputStream destination,
            Instant deadline
    ) {
        List<String> command = List.of(
                "git", "--no-replace-objects", "-C", repository.toString(),
                "cat-file", "blob", objectId
        );

        Process process;
        try {
            ProcessBuilder processBuilder = new ProcessBuilder(command);
            removeGitEnvironmentOverrides(processBuilder.environment());
            processBuilder.environment().put("GIT_OPTIONAL_LOCKS", "0");
            processBuilder.environment().put("GIT_TERMINAL_PROMPT", "0");
            process = processBuilder.start();
        } catch (IOException e) {
            throw new SnapshotExportException(
                    SnapshotErrorCode.REPOSITORY_NOT_FOUND,
                    e
            );
        }

        CompletableFuture<CapturedOutput> stderr =
                CompletableFuture.supplyAsync(
                        () -> capture(process.getErrorStream(), MAX_ERROR_OUTPUT_BYTES)
                );
        CompletableFuture<Long> copy = CompletableFuture.supplyAsync(() -> {
            try (InputStream source = process.getInputStream()) {
                byte[] buffer = new byte[8192];
                long total = 0;
                int count;
                while ((count = source.read(buffer)) != -1) {
                    if (Instant.now().isAfter(deadline)
                            || count > expectedSize - total) {
                        throw new SnapshotLimitIOException();
                    }
                    destination.write(buffer, 0, count);
                    total += count;
                }
                return total;
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });

        try {
            long copied = copy.get(remainingMillis(deadline), TimeUnit.MILLISECONDS);
            if (!process.waitFor(remainingMillis(deadline), TimeUnit.MILLISECONDS)) {
                terminate(process);
                throw new SnapshotExportException(
                        SnapshotErrorCode.SNAPSHOT_LIMIT_EXCEEDED
                );
            }
            stderr.get();
            if (process.exitValue() != 0 || copied != expectedSize) {
                throw new SnapshotExportException(
                        SnapshotErrorCode.EXPORT_FAILED
                );
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            terminate(process);
            throw new SnapshotExportException(
                    SnapshotErrorCode.EXPORT_FAILED,
                    e
            );
        } catch (TimeoutException e) {
            terminate(process);
            copy.cancel(true);
            stderr.cancel(true);
            throw new SnapshotExportException(
                    SnapshotErrorCode.SNAPSHOT_LIMIT_EXCEEDED,
                    e
            );
        } catch (ExecutionException e) {
            terminate(process);
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtimeException
                    && runtimeException.getCause() instanceof SnapshotLimitIOException) {
                throw new SnapshotExportException(
                        SnapshotErrorCode.SNAPSHOT_LIMIT_EXCEEDED,
                        cause
                );
            }
            throw new SnapshotExportException(
                    SnapshotErrorCode.EXPORT_FAILED,
                    cause
            );
        } finally {
            if (process.isAlive()) {
                terminate(process);
            }
        }
    }

    private static CapturedOutput capture(InputStream input, int maximumBytes) {
        try (InputStream stream = input;
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            boolean exceeded = false;
            int count;
            while ((count = stream.read(buffer)) != -1) {
                int writable = Math.min(count, maximumBytes - output.size());
                if (writable > 0) {
                    output.write(buffer, 0, writable);
                }
                if (writable != count) {
                    exceeded = true;
                }
            }
            return new CapturedOutput(output.toByteArray(), exceeded);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static long remainingMillis(Instant deadline) {
        long remaining = deadline.toEpochMilli() - System.currentTimeMillis();
        if (remaining <= 0) {
            throw new SnapshotExportException(
                    SnapshotErrorCode.SNAPSHOT_LIMIT_EXCEEDED
            );
        }
        return remaining;
    }

    private static void terminate(Process process) {
        process.destroyForcibly();
        try {
            process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void removeGitEnvironmentOverrides(Map<String, String> environment) {
        environment.keySet().removeIf(name -> name.startsWith("GIT_"));
    }

    record CommandOutput(byte[] bytes, int exitCode) {
        String text() {
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private record CapturedOutput(byte[] bytes, boolean exceededLimit) {
    }
}
