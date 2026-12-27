package ma.ensias.devpilot.buildtestserver.snapshot;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import org.apache.james.mime4j.MimeException;
import org.apache.james.mime4j.parser.AbstractContentHandler;
import org.apache.james.mime4j.parser.MimeStreamParser;
import org.apache.james.mime4j.stream.Field;
import org.apache.james.mime4j.stream.MimeConfig;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;

import tools.jackson.databind.ObjectMapper;

final class MultipartSnapshotReader {

    private static final int MAX_HEADER_LENGTH = 16_384;
    private static final int MAX_HEADER_COUNT = 32;
    private static final int MAX_LINE_LENGTH = 8_192;
    private static final int MAX_TOTAL_HEADER_COUNT = MAX_HEADER_COUNT * 3;
    private static final long MAX_TOTAL_HEADER_LENGTH = (long) MAX_HEADER_LENGTH * 3;
    private static final int MAX_PART_COUNT = 2;
    private static final int MAX_NESTING_DEPTH = 2;

    private final ObjectMapper objectMapper;
    private final GitSnapshotProperties properties;

    MultipartSnapshotReader(ObjectMapper objectMapper, GitSnapshotProperties properties) {
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    WorkspaceSnapshot read(InputStream response, String contentType) throws IOException {
        String boundary = parseBoundary(contentType);
        Path temporaryDirectory = null;
        Path archive = null;
        try {
            Files.createDirectories(properties.getTemporaryDirectory());
            temporaryDirectory = Files.createTempDirectory(
                    properties.getTemporaryDirectory(),
                    "devpilot-snapshot-"
            );
            archive = Files.createTempFile(temporaryDirectory, "snapshot-", ".zip");

            PartHandler handler = new PartHandler(archive);
            MimeConfig config = createMimeConfig(properties.getMaximumMultipartBytes());
            MimeStreamParser parser = new MimeStreamParser(config);
            parser.setContentHandler(handler);
            parser.parse(new java.io.SequenceInputStream(
                    new java.io.ByteArrayInputStream(
                            ("Content-Type: multipart/mixed; boundary=\"" + boundary + "\"\r\n"
                                    + "MIME-Version: 1.0\r\n\r\n")
                                    .getBytes(java.nio.charset.StandardCharsets.US_ASCII)
                    ),
                    response
            ));

            if (handler.manifestBytes == null || handler.partCount != 2
                    || handler.zipSize < 0 || !handler.multipartEnded) {
                throw new IOException("Incomplete multipart response");
            }
            SnapshotManifest manifest = objectMapper.readValue(
                    handler.manifestBytes,
                    SnapshotManifest.class
            );
            return new WorkspaceSnapshot(
                    manifest,
                    temporaryDirectory,
                    archive,
                    handler.zipSize
            );
        } catch (IOException | RuntimeException | MimeException exception) {
            cleanup(archive, temporaryDirectory);
            if (exception instanceof IOException ioException) {
                throw ioException;
            }
            throw new IOException("Invalid multipart snapshot response");
        }
    }

    static MimeConfig createMimeConfig(long maximumContentLength) {
        return MimeConfig.custom()
                .setStrictParsing(true)
                .setMaxHeaderLen(MAX_HEADER_LENGTH)
                .setMaxHeaderCount(MAX_HEADER_COUNT)
                .setMaxLineLen(MAX_LINE_LENGTH)
                .setMaxTotalHeaderCount(MAX_TOTAL_HEADER_COUNT)
                .setMaxTotalHeaderLen(MAX_TOTAL_HEADER_LENGTH)
                .setMaxPartCount(MAX_PART_COUNT)
                .setMaxNestingDepth(MAX_NESTING_DEPTH)
                .setMaxContentLen(maximumContentLength)
                .build();
    }

    private String parseBoundary(String contentType) throws IOException {
        try {
            MediaType mediaType = MediaType.parseMediaType(contentType);
            if (!"multipart".equalsIgnoreCase(mediaType.getType())
                    || !"mixed".equalsIgnoreCase(mediaType.getSubtype())) {
                throw new IOException("Unexpected multipart content type");
            }
            String boundary = mediaType.getParameter("boundary");
            if (boundary == null
                    || !boundary.matches("[A-Za-z0-9'()+_,./:=?-]{1,70}")) {
                throw new IOException("Invalid multipart boundary");
            }
            return boundary;
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid multipart content type");
        }
    }

    private void cleanup(Path archive, Path temporaryDirectory) throws IOException {
        IOException cleanupFailure = null;
        try {
            if (archive != null) {
                Files.deleteIfExists(archive);
            }
        } catch (IOException exception) {
            cleanupFailure = exception;
        }
        try {
            if (temporaryDirectory != null) {
                Files.deleteIfExists(temporaryDirectory);
            }
        } catch (IOException exception) {
            if (cleanupFailure == null) {
                cleanupFailure = exception;
            } else {
                cleanupFailure.addSuppressed(exception);
            }
        }
        if (cleanupFailure != null) {
            throw cleanupFailure;
        }
    }

    private final class PartHandler extends AbstractContentHandler {

        private final Path archive;
        private Map<String, String> headers;
        private int partCount;
        private int multipartCount;
        private boolean multipartEnded;
        private byte[] manifestBytes;
        private long zipSize = -1;

        private PartHandler(Path archive) {
            this.archive = archive;
        }

        @Override
        public void startMultipart(org.apache.james.mime4j.stream.BodyDescriptor descriptor)
                throws MimeException {
            multipartCount++;
            if (multipartCount != 1
                    || !"multipart/mixed".equalsIgnoreCase(descriptor.getMimeType())) {
                throw new MimeException("Unexpected nested multipart");
            }
        }

        @Override
        public void startBodyPart() {
            partCount++;
            headers = new HashMap<>();
        }

        @Override
        public void field(Field field) throws MimeException {
            if (headers == null) {
                return;
            }
            String name = field.getName().toLowerCase(Locale.ROOT);
            if (headers.putIfAbsent(name, field.getBody()) != null) {
                throw new MimeException("Duplicate MIME header");
            }
        }

        @Override
        public void body(
                org.apache.james.mime4j.stream.BodyDescriptor descriptor,
                InputStream body
        ) throws IOException {
            if (headers == null || partCount > 2) {
                throw new IOException("Unexpected MIME part");
            }
            String contentType = headers.get("content-type");
            String dispositionHeader = headers.get("content-disposition");
            String transferEncoding = headers.get("content-transfer-encoding");
            if (contentType == null || dispositionHeader == null
                    || (transferEncoding != null
                    && !transferEncoding.equalsIgnoreCase("7bit")
                    && !transferEncoding.equalsIgnoreCase("8bit")
                    && !transferEncoding.equalsIgnoreCase("binary"))) {
                throw new IOException("Invalid MIME part headers");
            }

            ContentDisposition disposition;
            MediaType mediaType;
            try {
                disposition = ContentDisposition.parse(dispositionHeader);
                mediaType = MediaType.parseMediaType(contentType);
            } catch (IllegalArgumentException exception) {
                throw new IOException("Invalid MIME part headers");
            }

            if ("manifest".equals(disposition.getName())
                    && "application".equalsIgnoreCase(mediaType.getType())
                    && "json".equalsIgnoreCase(mediaType.getSubtype())
                    && manifestBytes == null) {
                manifestBytes = readBounded(
                        body,
                        properties.getMaximumManifestBytes(),
                        properties.getMaximumMultipartBytes()
                );
            } else if ("snapshot.zip".equals(disposition.getFilename())
                    && "application".equalsIgnoreCase(mediaType.getType())
                    && "zip".equalsIgnoreCase(mediaType.getSubtype())
                    && zipSize < 0) {
                zipSize = copyBounded(
                        body,
                        archive,
                        properties.getMaximumZipBytes(),
                        properties.getMaximumMultipartBytes()
                );
            } else {
                throw new IOException("Unexpected or duplicate MIME part");
            }
            headers = null;
        }

        @Override
        public void endMultipart() {
            multipartEnded = true;
        }

        @Override
        public void preamble(InputStream input) throws IOException {
            if (input.read() != -1) {
                throw new IOException("Unexpected multipart preamble");
            }
        }

        @Override
        public void epilogue(InputStream input) throws IOException {
            if (input.read() != -1) {
                throw new IOException("Unexpected multipart epilogue");
            }
        }
    }

    private static byte[] readBounded(
            InputStream input,
            long maximumPartBytes,
            long maximumTotalBytes
    ) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        copyBounded(input, output, maximumPartBytes, maximumTotalBytes);
        return output.toByteArray();
    }

    private static long copyBounded(
            InputStream input,
            Path destination,
            long maximumPartBytes,
            long maximumTotalBytes
    ) throws IOException {
        try (OutputStream output = Files.newOutputStream(destination)) {
            return copyBounded(input, output, maximumPartBytes, maximumTotalBytes);
        }
    }

    private static long copyBounded(
            InputStream input,
            OutputStream output,
            long maximumPartBytes,
            long maximumTotalBytes
    ) throws IOException {
        byte[] buffer = new byte[8192];
        long total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            total = Math.addExact(total, count);
            if (total > maximumPartBytes || total > maximumTotalBytes) {
                throw new SnapshotSizeLimitException();
            }
            output.write(buffer, 0, count);
        }
        return total;
    }
}
