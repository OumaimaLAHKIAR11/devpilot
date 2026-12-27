package ma.ensias.devpilot.buildtestserver.snapshot;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;

@Component
public final class GitSnapshotClient {

    private static final String SNAPSHOT_PATH = "/internal/workspace-snapshots";

    private final GitSnapshotProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final MultipartSnapshotReader multipartReader;

    public GitSnapshotClient(
            GitSnapshotProperties properties,
            ObjectMapper objectMapper
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        validateProperties(properties);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.getConnectionTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        this.multipartReader = new MultipartSnapshotReader(objectMapper, properties);
    }

    public WorkspaceSnapshot fetch(String workspaceId, String commitSha) {
        if (workspaceId == null
                || !workspaceId.matches("[a-zA-Z0-9_-]{1,64}")
                || commitSha == null
                || !commitSha.matches("[a-f0-9]{40}|[a-f0-9]{64}")) {
            throw new SnapshotClientException(
                    SnapshotClientException.Code.INVALID_RESPONSE
            );
        }
        if (properties.getApiKey().isBlank()) {
            throw new SnapshotClientException(SnapshotClientException.Code.CONFIGURATION);
        }

        long deadlineNanos = System.nanoTime()
                + properties.getTransferTimeout().toNanos();
        HttpResponse<InputStream> response;
        try {
            byte[] requestBody = objectMapper.writeValueAsBytes(
                    new SnapshotRequest(workspaceId, commitSha)
            );
            URI endpoint = properties.getBaseUrl().resolve(SNAPSHOT_PATH);
            Duration requestTimeout = remainingTimeout(deadlineNanos);
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .timeout(requestTimeout)
                    .header("Authorization", properties.getApiKey())
                    .header("Content-Type", "application/json")
                    .header("Accept", "multipart/mixed")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(requestBody))
                    .build();
            response = httpClient.send(
                    request,
                    HttpResponse.BodyHandlers.ofInputStream()
            );
        } catch (HttpTimeoutException exception) {
            throw new SnapshotClientException(SnapshotClientException.Code.TIMEOUT);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new SnapshotClientException(SnapshotClientException.Code.REMOTE_ERROR);
        } catch (SnapshotClientException exception) {
            throw exception;
        } catch (IOException | RuntimeException exception) {
            throw new SnapshotClientException(SnapshotClientException.Code.REMOTE_ERROR);
        }

        if (response.statusCode() == 401 || response.statusCode() == 403) {
            closeQuietly(response.body());
            throw new SnapshotClientException(
                    SnapshotClientException.Code.AUTHENTICATION_FAILED
            );
        }
        if (response.statusCode() != 200) {
            closeQuietly(response.body());
            throw new SnapshotClientException(SnapshotClientException.Code.REMOTE_ERROR);
        }

        long contentLength = response.headers()
                .firstValueAsLong("Content-Length")
                .orElse(-1);
        if (contentLength > properties.getMaximumMultipartBytes()) {
            closeQuietly(response.body());
            throw new SnapshotClientException(SnapshotClientException.Code.TOO_LARGE);
        }
        String contentType = response.headers()
                .firstValue("Content-Type")
                .orElse("");

        long remainingNanos = remainingNanos(deadlineNanos);
        if (remainingNanos <= 0) {
            closeQuietly(response.body());
            throw new SnapshotClientException(SnapshotClientException.Code.TIMEOUT);
        }

        AtomicBoolean timedOut = new AtomicBoolean();
        AtomicReference<WorkspaceSnapshot> parsedSnapshot = new AtomicReference<>();
        FutureTask<WorkspaceSnapshot> parserTask = new FutureTask<>(() -> {
            WorkspaceSnapshot snapshot;
            try (InputStream bounded = new BoundedInputStream(
                    response.body(),
                    properties.getMaximumMultipartBytes()
            )) {
                snapshot = multipartReader.read(bounded, contentType);
            }
            parsedSnapshot.set(snapshot);
            if (timedOut.get()) {
                snapshot.close();
                throw new IOException("Snapshot transfer timed out");
            }
            return snapshot;
        });
        Thread.ofVirtual()
                .name("git-snapshot-response-parser")
                .start(parserTask);

        try {
            WorkspaceSnapshot snapshot = parserTask.get(
                    remainingNanos,
                    TimeUnit.NANOSECONDS
            );
            if (!snapshot.manifest().commitSha().equalsIgnoreCase(commitSha)) {
                throw invalidResponseAfterCleanup(snapshot);
            }
            return snapshot;
        } catch (TimeoutException exception) {
            timedOut.set(true);
            closeQuietly(response.body());
            parserTask.cancel(true);
            SnapshotClientException timeout = new SnapshotClientException(
                    SnapshotClientException.Code.TIMEOUT
            );
            closeSnapshot(parsedSnapshot.get(), timeout);
            throw timeout;
        } catch (InterruptedException exception) {
            timedOut.set(true);
            closeQuietly(response.body());
            parserTask.cancel(true);
            Thread.currentThread().interrupt();
            SnapshotClientException interrupted = new SnapshotClientException(
                    SnapshotClientException.Code.REMOTE_ERROR
            );
            closeSnapshot(parsedSnapshot.get(), interrupted);
            throw interrupted;
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof SnapshotSizeLimitException) {
                throw new SnapshotClientException(SnapshotClientException.Code.TOO_LARGE);
            }
            throw new SnapshotClientException(SnapshotClientException.Code.INVALID_RESPONSE);
        }
    }

    private static void validateProperties(GitSnapshotProperties properties) {
        URI baseUrl = properties.getBaseUrl();
        Duration connectTimeout = properties.getConnectionTimeout();
        Duration transferTimeout = properties.getTransferTimeout();
        if (baseUrl == null
                || (!"http".equalsIgnoreCase(baseUrl.getScheme())
                && !"https".equalsIgnoreCase(baseUrl.getScheme()))
                || baseUrl.getHost() == null
                || connectTimeout == null || connectTimeout.isZero()
                || connectTimeout.isNegative()
                || transferTimeout == null || transferTimeout.isZero()
                || transferTimeout.isNegative()
                || transferTimeout.toMillis() <= 0
                || properties.getMaximumMultipartBytes() <= 0
                || properties.getMaximumManifestBytes() <= 0
                || properties.getMaximumZipBytes() <= 0
                || properties.getMaximumZipBytes()
                > properties.getMaximumMultipartBytes()
                || properties.getTemporaryDirectory() == null) {
            throw new SnapshotClientException(SnapshotClientException.Code.CONFIGURATION);
        }
    }

    private static Duration remainingTimeout(long deadlineNanos) {
        long remaining = remainingNanos(deadlineNanos);
        if (remaining <= 0) {
            throw new SnapshotClientException(SnapshotClientException.Code.TIMEOUT);
        }
        return Duration.ofNanos(remaining);
    }

    private static long remainingNanos(long deadlineNanos) {
        return deadlineNanos - System.nanoTime();
    }

    static SnapshotClientException invalidResponseAfterCleanup(
            WorkspaceSnapshot snapshot
    ) {
        SnapshotClientException invalidResponse = new SnapshotClientException(
                SnapshotClientException.Code.INVALID_RESPONSE
        );
        try {
            snapshot.close();
        } catch (IOException cleanupFailure) {
            invalidResponse.addSuppressed(cleanupFailure);
        }
        return invalidResponse;
    }

    private static void closeSnapshot(
            WorkspaceSnapshot snapshot,
            SnapshotClientException primaryFailure
    ) {
        if (snapshot != null) {
            try {
                snapshot.close();
            } catch (IOException exception) {
                primaryFailure.addSuppressed(exception);
            }
        }
    }

    private static void closeQuietly(InputStream stream) {
        try {
            stream.close();
        } catch (IOException ignored) {
            // Closing a failed or timed-out HTTP body is best effort.
        }
    }

    private static final class BoundedInputStream extends FilterInputStream {

        private final long maximumBytes;
        private long bytesRead;

        private BoundedInputStream(InputStream input, long maximumBytes) {
            super(input);
            this.maximumBytes = maximumBytes;
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value != -1) {
                count(1);
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int count = super.read(buffer, offset, length);
            if (count > 0) {
                count(count);
            }
            return count;
        }

        private void count(int count) throws IOException {
            bytesRead += count;
            if (bytesRead > maximumBytes) {
                throw new SnapshotSizeLimitException();
            }
        }
    }
}
