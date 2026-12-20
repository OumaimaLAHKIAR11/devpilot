package ma.ensias.devpilot.gitserver.snapshot;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

public final class PreparedSnapshot implements AutoCloseable {

    private final Path temporaryDirectory;
    private final Path archive;
    private final byte[] manifestJson;
    private final SnapshotManifest manifest;
    private final Path temporaryRoot;
    private final Instant deadline;
    private final Runnable releasePermit;
    private final long contentLength;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final String boundary = "devpilot-" + UUID.randomUUID();

    PreparedSnapshot(
            Path temporaryRoot,
            Path temporaryDirectory,
            Path archive,
            long archiveSizeBytes,
            byte[] manifestJson,
            SnapshotManifest manifest,
            Instant deadline,
            Runnable releasePermit
    ) {
        this.temporaryRoot = temporaryRoot;
        this.temporaryDirectory = temporaryDirectory;
        this.archive = archive;
        this.manifestJson = manifestJson.clone();
        this.manifest = manifest;
        this.deadline = deadline;
        this.releasePermit = releasePermit;
        this.contentLength = multipartLength(
                boundary,
                manifestJson.length,
                archiveSizeBytes
        );
    }

    public SnapshotManifest manifest() {
        return manifest;
    }

    public String boundary() {
        return boundary;
    }

    public long contentLength() {
        return contentLength;
    }

    public void writeMultipart(OutputStream output) throws IOException {
        ensureOpen();
        if (Instant.now().isAfter(deadline)) {
            throw new IOException("Snapshot export duration exceeded");
        }
        output.write(("--" + boundary + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Disposition: form-data; name=\"manifest\"\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        output.write(manifestJson);
        output.write(("\r\n--" + boundary + "\r\n"
                + "Content-Type: application/zip\r\n"
                + "Content-Disposition: attachment; filename=\"snapshot.zip\"\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));

        try (InputStream input = Files.newInputStream(archive)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (Instant.now().isAfter(deadline)) {
                    throw new IOException("Snapshot export duration exceeded");
                }
                output.write(buffer, 0, count);
            }
        }
        output.write(("\r\n--" + boundary + "--\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        output.flush();
    }

    @Override
    public void close() throws IOException {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        try {
            SnapshotExporter.deleteOwnedDirectory(temporaryRoot, temporaryDirectory);
        } finally {
            releasePermit.run();
        }
    }

    private void ensureOpen() throws IOException {
        if (closed.get()) {
            throw new IOException("Snapshot export is closed");
        }
    }

    private static long multipartLength(
            String boundary,
            int manifestSize,
            long archiveSize
    ) {
        byte[] manifestHeaders = ("--" + boundary + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Disposition: form-data; name=\"manifest\"\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII);
        byte[] archiveHeaders = ("\r\n--" + boundary + "\r\n"
                + "Content-Type: application/zip\r\n"
                + "Content-Disposition: attachment; filename=\"snapshot.zip\"\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII);
        byte[] closingBoundary = ("\r\n--" + boundary + "--\r\n")
                .getBytes(StandardCharsets.US_ASCII);
        return Math.addExact(
                Math.addExact(
                        Math.addExact(manifestHeaders.length, manifestSize),
                        archiveHeaders.length
                ),
                Math.addExact(archiveSize, closingBoundary.length)
        );
    }
}
