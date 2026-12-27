package ma.ensias.devpilot.buildtestserver.snapshot;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitSnapshotClientTest {

    private static final String COMMIT_SHA = "a".repeat(40);
    private static final String API_KEY = "test-snapshot-key";

    @TempDir
    Path temporaryDirectory;

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void sendsJsonAndRawAuthorizationAndAcceptsZipWithoutNameParameter()
            throws Exception {
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        AtomicReference<String> requestContentType = new AtomicReference<>();
        byte[] zip = new byte[] {'P', 'K', 3, 4};
        startServer(exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            requestContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            requestBody.set(new String(
                    exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8
            ));
            byte[] response = multipart(zip, manifestPart(), null);
            exchange.getResponseHeaders().set(
                    "Content-Type",
                    "multipart/mixed; boundary=devpilot-test"
            );
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });

        GitSnapshotProperties properties = properties();
        GitSnapshotClient client = new GitSnapshotClient(properties, new ObjectMapper());
        WorkspaceSnapshot snapshot = client.fetch("workspace-1", COMMIT_SHA);
        Path archive = snapshot.archivePath();

        assertEquals(API_KEY, authorization.get());
        assertEquals("application/json", requestContentType.get());
        assertEquals(
                "{\"workspaceId\":\"workspace-1\",\"commitSha\":\"" + COMMIT_SHA + "\"}",
                requestBody.get()
        );
        assertEquals(COMMIT_SHA, snapshot.manifest().commitSha());
        assertArrayEquals(zip, Files.readAllBytes(archive));
        snapshot.close();
        assertFalse(Files.exists(archive));
        assertEquals(0, countChildren(temporaryDirectory));
    }

    @Test
    void mapsAuthenticationFailureWithoutExposingResponseBody() throws Exception {
        String secretInBody = "body-must-not-be-exposed";
        startServer(exchange -> {
            byte[] body = secretInBody.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(401, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        SnapshotClientException exception = assertThrows(
                SnapshotClientException.class,
                () -> new GitSnapshotClient(properties(), new ObjectMapper())
                        .fetch("workspace-1", COMMIT_SHA)
        );

        assertEquals(
                SnapshotClientException.Code.AUTHENTICATION_FAILED,
                exception.code()
        );
        assertFalse(exception.getMessage().contains(secretInBody));
        assertFalse(exception.getMessage().contains(API_KEY));
    }

    @Test
    void rejectsNonSuccessHttpResponses() throws Exception {
        startServer(exchange -> {
            byte[] body = "private upstream detail".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(500, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        SnapshotClientException exception = assertThrows(
                SnapshotClientException.class,
                () -> new GitSnapshotClient(properties(), new ObjectMapper())
                        .fetch("workspace-1", COMMIT_SHA)
        );

        assertEquals(SnapshotClientException.Code.REMOTE_ERROR, exception.code());
        assertFalse(exception.getMessage().contains("private upstream detail"));
    }

    @Test
    void preservesInvalidResponseWhenSnapshotCleanupFails() throws Exception {
        Path ownedDirectory = Files.createDirectory(
                temporaryDirectory.resolve("snapshot-owned")
        );
        Path archive = Files.createFile(ownedDirectory.resolve("snapshot.zip"));
        Path remainingFile = Files.createFile(ownedDirectory.resolve("keep.txt"));
        WorkspaceSnapshot snapshot = new WorkspaceSnapshot(
                new SnapshotManifest(COMMIT_SHA, List.of()),
                ownedDirectory,
                archive,
                0
        );

        SnapshotClientException exception = assertThrows(
                SnapshotClientException.class,
                () -> {
                    throw GitSnapshotClient.invalidResponseAfterCleanup(snapshot);
                }
        );

        assertEquals(SnapshotClientException.Code.INVALID_RESPONSE, exception.code());
        assertEquals(1, exception.getSuppressed().length);
        assertTrue(exception.getSuppressed()[0] instanceof DirectoryNotEmptyException);
        assertFalse(Files.exists(archive));
        assertTrue(Files.exists(remainingFile));
        assertTrue(Files.exists(ownedDirectory));
    }

    @Test
    void rejectsOversizedMultipartResponse() throws Exception {
        byte[] response = multipart(new byte[64], manifestPart(), null);
        startServer(exchange -> {
            exchange.getResponseHeaders().set(
                    "Content-Type",
                    "multipart/mixed; boundary=devpilot-test"
            );
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });

        GitSnapshotProperties properties = properties();
        properties.setMaximumMultipartBytes(32);
        properties.setMaximumZipBytes(16);
        SnapshotClientException exception = assertThrows(
                SnapshotClientException.class,
                () -> new GitSnapshotClient(properties, new ObjectMapper())
                        .fetch("workspace-1", COMMIT_SHA)
        );

        assertEquals(SnapshotClientException.Code.TOO_LARGE, exception.code());
        assertEquals(0, countChildren(temporaryDirectory));
    }

    @Test
    void enforcesTransferTimeoutWhileReadingBody() throws Exception {
        startServer(exchange -> {
            exchange.getResponseHeaders().set(
                    "Content-Type",
                    "multipart/mixed; boundary=devpilot-test"
            );
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(
                    "--devpilot-test\r\n".getBytes(StandardCharsets.US_ASCII)
            );
            exchange.getResponseBody().flush();
            try {
                Thread.sleep(1000);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });

        GitSnapshotProperties properties = properties();
        properties.setTransferTimeout(Duration.ofMillis(100));
        SnapshotClientException exception = assertThrows(
                SnapshotClientException.class,
                () -> new GitSnapshotClient(properties, new ObjectMapper())
                        .fetch("workspace-1", COMMIT_SHA)
        );

        assertEquals(SnapshotClientException.Code.TIMEOUT, exception.code());
        awaitTemporaryFilesCleaned();
        assertEquals(0, countChildren(temporaryDirectory));
    }

    @Test
    void timeSpentWaitingForHeadersReducesBodyTransferTime() throws Exception {
        AtomicLong bodyStartedNanos = new AtomicLong(Long.MIN_VALUE);
        startServer(exchange -> {
            try {
                Thread.sleep(500);
                exchange.getResponseHeaders().set(
                        "Content-Type",
                        "multipart/mixed; boundary=devpilot-test"
                );
                exchange.sendResponseHeaders(200, 0);
                bodyStartedNanos.set(System.nanoTime());
                exchange.getResponseBody().write(
                        "--devpilot-test\r\n".getBytes(StandardCharsets.US_ASCII)
                );
                exchange.getResponseBody().flush();
                Thread.sleep(1500);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });

        GitSnapshotProperties properties = properties();
        properties.setTransferTimeout(Duration.ofMillis(900));
        long fetchStartedNanos = System.nanoTime();
        SnapshotClientException exception = assertThrows(
                SnapshotClientException.class,
                () -> new GitSnapshotClient(properties, new ObjectMapper())
                        .fetch("workspace-1", COMMIT_SHA)
        );
        long bodyWaitNanos = System.nanoTime() - bodyStartedNanos.get();
        long totalWaitMillis = TimeUnit.NANOSECONDS.toMillis(
                System.nanoTime() - fetchStartedNanos
        );

        assertTrue(bodyStartedNanos.get() != Long.MIN_VALUE);
        assertEquals(SnapshotClientException.Code.TIMEOUT, exception.code());
        assertTrue(bodyWaitNanos < Duration.ofMillis(700).toNanos());
        assertTrue(totalWaitMillis < 1200);
        awaitTemporaryFilesCleaned();
        assertEquals(0, countChildren(temporaryDirectory));
    }

    @Test
    void rejectsInvalidAndTruncatedMultipartAndCleansTemporaryFiles()
            throws Exception {
        MultipartSnapshotReader reader = reader(properties());

        assertThrows(
                IOException.class,
                () -> reader.read(
                        new java.io.ByteArrayInputStream(new byte[0]),
                        "multipart/mixed"
                )
        );
        assertEquals(0, countChildren(temporaryDirectory));

        byte[] truncated = multipart(new byte[] {'P', 'K'}, manifestPart(), null);
        truncated = java.util.Arrays.copyOf(
                truncated,
                truncated.length - "--devpilot-test--\r\n".length()
        );
        byte[] finalTruncated = truncated;
        assertThrows(
                IOException.class,
                () -> reader.read(
                        new java.io.ByteArrayInputStream(finalTruncated),
                        "multipart/mixed; boundary=devpilot-test"
                )
        );
        assertEquals(0, countChildren(temporaryDirectory));
    }

    @Test
    void rejectsMissingDuplicateAndUnexpectedParts() throws Exception {
        MultipartSnapshotReader reader = reader(properties());
        String manifest = manifestPart();
        byte[] zip = new byte[] {'P', 'K'};

        assertInvalidAndCleaned(reader, multipart(null, manifest, null));
        assertInvalidAndCleaned(reader, multipart(zip, manifest, manifest));
        assertInvalidAndCleaned(
                reader,
                multipartWithManifestType(zip, "text/plain", manifest, null)
        );
        assertInvalidAndCleaned(reader, multipart(zip, manifest, null), "text/plain");
        assertInvalidAndCleaned(
                reader,
                multipart(zip, manifest, null),
                "multipart/mixed; boundary=bad boundary"
        );
    }

    @Test
    void acceptsZipDispositionWithOptionalNameParameter() throws Exception {
        MultipartSnapshotReader reader = reader(properties());
        byte[] zip = new byte[] {'P', 'K', 3, 4};

        WorkspaceSnapshot namedSnapshot = reader.read(
                new java.io.ByteArrayInputStream(
                        multipartWithZipName(zip, manifestPart(), "snapshot-archive", false)
                ),
                "multipart/mixed; boundary=devpilot-test"
        );
        assertArrayEquals(zip, Files.readAllBytes(namedSnapshot.archivePath()));
        namedSnapshot.close();

        WorkspaceSnapshot unnamedSnapshot = reader.read(
                new java.io.ByteArrayInputStream(multipart(zip, manifestPart(), null)),
                "multipart/mixed; boundary=devpilot-test"
        );
        assertArrayEquals(zip, Files.readAllBytes(unnamedSnapshot.archivePath()));
        unnamedSnapshot.close();
        assertEquals(0, countChildren(temporaryDirectory));
    }

    @Test
    void rejectsDuplicateZipPartsAndCleansTemporaryFiles() throws Exception {
        assertInvalidAndCleaned(
                reader(properties()),
                multipartWithZipName(
                        new byte[] {'P', 'K'},
                        manifestPart(),
                        "snapshot-archive",
                        true
                )
        );
    }

    @Test
    void enforcesManifestAndZipLimits() throws Exception {
        GitSnapshotProperties manifestLimited = properties();
        manifestLimited.setMaximumManifestBytes(8);
        assertInvalidAndCleaned(
                reader(manifestLimited),
                multipart(new byte[] {'P', 'K'}, manifestPart(), null)
        );

        GitSnapshotProperties zipLimited = properties();
        zipLimited.setMaximumZipBytes(1);
        assertInvalidAndCleaned(
                reader(zipLimited),
                multipart(new byte[] {'P', 'K'}, manifestPart(), null)
        );
    }

    private void assertInvalidAndCleaned(
            MultipartSnapshotReader reader,
            byte[] response
    ) throws Exception {
        assertInvalidAndCleaned(reader, response, "multipart/mixed; boundary=devpilot-test");
    }

    private void assertInvalidAndCleaned(
            MultipartSnapshotReader reader,
            byte[] response,
            String contentType
    ) throws Exception {
        assertThrows(
                IOException.class,
                () -> reader.read(
                        new java.io.ByteArrayInputStream(response),
                        contentType
                )
        );
        assertEquals(0, countChildren(temporaryDirectory));
    }

    private GitSnapshotProperties properties() {
        GitSnapshotProperties properties = new GitSnapshotProperties();
        properties.setBaseUrl(server == null
                ? java.net.URI.create("http://127.0.0.1:8083")
                : java.net.URI.create(
                        "http://127.0.0.1:" + server.getAddress().getPort()
                ));
        properties.setApiKey(API_KEY);
        properties.setTemporaryDirectory(temporaryDirectory);
        return properties;
    }

    private MultipartSnapshotReader reader(GitSnapshotProperties properties) {
        return new MultipartSnapshotReader(new ObjectMapper(), properties);
    }

    private void startServer(
            com.sun.net.httpserver.HttpHandler handler
    ) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/workspace-snapshots", handler);
        server.start();
    }

    private static byte[] multipart(
            byte[] zip,
            String manifestPart,
            String additionalPart
    ) throws IOException {
        return multipartWithZipName(
                zip,
                "application/json",
                manifestPart,
                additionalPart,
                null,
                false
        );
    }

    private static byte[] multipartWithManifestType(
            byte[] zip,
            String manifestContentType,
            String manifestPart,
            String additionalPart
    ) throws IOException {
        return multipartWithZipName(
                zip,
                manifestContentType,
                manifestPart,
                additionalPart,
                null,
                false
        );
    }

    private static byte[] multipartWithZipName(
            byte[] zip,
            String manifestPart,
            String zipName,
            boolean duplicateZip
    ) throws IOException {
        return multipartWithZipName(
                zip,
                "application/json",
                manifestPart,
                null,
                zipName,
                duplicateZip
        );
    }

    private static byte[] multipartWithZipName(
            byte[] zip,
            String manifestContentType,
            String manifestPart,
            String additionalPart,
            String zipName,
            boolean duplicateZip
    ) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        writeAscii(output, "--devpilot-test\r\n");
        writeAscii(output, "Content-Type: " + manifestContentType + "; charset=utf-8\r\n");
        writeAscii(output, "Content-Disposition: form-data; name=\"manifest\"\r\n\r\n");
        writeAscii(output, manifestPart);
        if (zip != null) {
            writeZipPart(output, zip, zipName);
            if (duplicateZip) {
                writeZipPart(output, zip, zipName);
            }
        }
        if (additionalPart != null) {
            writeAscii(output, "\r\n--devpilot-test\r\n");
            writeAscii(output, "Content-Type: application/json\r\n");
            writeAscii(output, "Content-Disposition: form-data; name=\"manifest\"\r\n\r\n");
            writeAscii(output, additionalPart);
        }
        writeAscii(output, "\r\n--devpilot-test--\r\n");
        return output.toByteArray();
    }

    private static void writeZipPart(
            ByteArrayOutputStream output,
            byte[] zip,
            String zipName
    ) throws IOException {
        writeAscii(output, "\r\n--devpilot-test\r\n");
        writeAscii(output, "Content-Type: application/zip\r\n");
        String disposition = "Content-Disposition: attachment;";
        if (zipName != null) {
            disposition += " name=\"" + zipName + "\";";
        }
        disposition += " filename=\"snapshot.zip\"\r\n\r\n";
        writeAscii(output, disposition);
        output.write(zip);
    }

    private static String manifestPart() {
        return "{\"commitSha\":\"" + COMMIT_SHA
                + "\",\"files\":[{\"path\":\"pom.xml\",\"sizeBytes\":4,\"sha256\":\""
                + "0".repeat(64) + "\"}]}";
    }

    private static void writeAscii(ByteArrayOutputStream output, String value)
            throws IOException {
        output.write(value.getBytes(StandardCharsets.US_ASCII));
    }

    private static long countChildren(Path directory) throws IOException {
        try (var children = Files.list(directory)) {
            return children.count();
        }
    }

    private void awaitTemporaryFilesCleaned() throws Exception {
        for (int attempt = 0; attempt < 100; attempt++) {
            if (countChildren(temporaryDirectory) == 0) {
                return;
            }
            Thread.sleep(10);
        }
    }
}
