package ma.ensias.devpilot.buildtestserver.snapshot;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;

public final class ValidatedSnapshot implements AutoCloseable {

    private final SnapshotManifest manifest;
    private final ZipFile zipFile;
    private final Map<String, ZipArchiveEntry> entries;
    private final Path privateArchive;
    private final Path privateDirectory;
    private final long maximumFileBytes;
    private boolean closeStarted;
    private boolean zipClosed;
    private boolean archiveDeleted;
    private boolean directoryDeleted;
    private boolean closed;

    ValidatedSnapshot(
            SnapshotManifest manifest,
            ZipFile zipFile,
            Map<String, ZipArchiveEntry> entries,
            Path privateArchive,
            Path privateDirectory,
            long maximumFileBytes
    ) {
        this.manifest = Objects.requireNonNull(manifest, "manifest is required");
        this.zipFile = Objects.requireNonNull(zipFile, "zip file is required");
        this.entries = Map.copyOf(entries);
        this.privateArchive = Objects.requireNonNull(
                privateArchive,
                "private archive is required"
        );
        this.privateDirectory = Objects.requireNonNull(
                privateDirectory,
                "private directory is required"
        );
        this.maximumFileBytes = maximumFileBytes;
    }

    public SnapshotManifest manifest() {
        return manifest;
    }

    synchronized InputStream openEntry(SnapshotFileEntry file) throws IOException {
        if (closeStarted || closed) {
            throw new IllegalStateException("Validated snapshot is closed");
        }
        ZipArchiveEntry entry = requireEntry(file);
        if (file.sizeBytes() > maximumFileBytes
                || file.sizeBytes() > Integer.MAX_VALUE) {
            throw new IOException("Snapshot entry exceeds the configured size limit");
        }

        SnapshotEntryBuffer verifiedContent = new SnapshotEntryBuffer();
        MessageDigest digest = newSha256();
        long contentBytes = 0;
        byte[] buffer = new byte[16_384];
        try (InputStream input = zipFile.getInputStream(entry)) {
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (read > file.sizeBytes() - contentBytes
                        || read > maximumFileBytes - contentBytes) {
                    throw new IOException("Snapshot entry changed after validation");
                }
                verifiedContent.write(buffer, 0, read);
                digest.update(buffer, 0, read);
                contentBytes += read;
            }
        }
        if (contentBytes != file.sizeBytes()
                || !MessageDigest.isEqual(
                        digest.digest(),
                        HexFormat.of().parseHex(file.sha256())
                )) {
            throw new IOException("Snapshot entry changed after validation");
        }
        return verifiedContent.asInputStream();
    }

    synchronized long copyEntryTo(
            SnapshotFileEntry file,
            OutputStream destination,
            long maximumBytes,
            long deadlineNanos
    ) throws IOException {
        if (closeStarted || closed) {
            throw new IllegalStateException("Validated snapshot is closed");
        }
        Objects.requireNonNull(destination, "destination is required");
        if (maximumBytes < 0) {
            throw new IllegalArgumentException("maximumBytes cannot be negative");
        }

        ZipArchiveEntry entry = requireEntry(file);
        if (file.sizeBytes() > maximumBytes
                || file.sizeBytes() > maximumFileBytes) {
            throw new IOException("Snapshot entry exceeds the configured size limit");
        }
        checkDeadline(deadlineNanos);

        MessageDigest digest = newSha256();
        long copiedBytes = 0;
        byte[] buffer = new byte[16_384];
        try (InputStream input = zipFile.getInputStream(entry)) {
            int read;
            while ((read = input.read(buffer)) != -1) {
                checkDeadline(deadlineNanos);
                long nextCount;
                try {
                    nextCount = Math.addExact(copiedBytes, read);
                } catch (ArithmeticException exception) {
                    throw new IOException("Snapshot entry size overflow", exception);
                }
                if (nextCount > file.sizeBytes()
                        || nextCount > maximumBytes
                        || nextCount > maximumFileBytes) {
                    throw new IOException("Snapshot entry exceeds the configured size limit");
                }

                digest.update(buffer, 0, read);
                destination.write(buffer, 0, read);
                copiedBytes = nextCount;
            }
        }

        checkDeadline(deadlineNanos);
        if (copiedBytes != file.sizeBytes()
                || !MessageDigest.isEqual(
                        digest.digest(),
                        HexFormat.of().parseHex(file.sha256())
                )) {
            throw new IOException("Snapshot entry changed after validation");
        }
        return copiedBytes;
    }

    private ZipArchiveEntry requireEntry(SnapshotFileEntry file) {
        Objects.requireNonNull(file, "file is required");
        SnapshotFileEntry manifestFile = manifest.files().stream()
                .filter(candidate -> candidate.path().equals(file.path()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Entry is not part of this snapshot"
                ));
        if (!manifestFile.equals(file)) {
            throw new IllegalArgumentException("Entry metadata does not match manifest");
        }
        ZipArchiveEntry entry = entries.get(file.path());
        if (entry == null) {
            throw new IllegalStateException("Validated archive entry is unavailable");
        }
        return entry;
    }

    private static void checkDeadline(long deadlineNanos) throws IOException {
        if (System.nanoTime() - deadlineNanos >= 0) {
            throw new IOException("Snapshot entry copy exceeded its time limit");
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        closeStarted = true;
        IOException failure = null;
        if (!zipClosed) {
            try {
                zipFile.close();
                zipClosed = true;
            } catch (IOException exception) {
                failure = exception;
            }
        }
        if (!archiveDeleted) {
            try {
                Files.deleteIfExists(privateArchive);
                archiveDeleted = true;
            } catch (IOException exception) {
                failure = combine(failure, exception);
            }
        }
        if (!directoryDeleted) {
            try {
                Files.deleteIfExists(privateDirectory);
                directoryDeleted = true;
            } catch (IOException exception) {
                failure = combine(failure, exception);
            }
        }
        if (failure != null) {
            throw failure;
        }
        closed = true;
    }

    private static IOException combine(IOException primary, IOException next) {
        if (primary == null) {
            return next;
        }
        primary.addSuppressed(next);
        return primary;
    }

    private static MessageDigest newSha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IOException("SHA-256 is unavailable", exception);
        }
    }

    private static final class SnapshotEntryBuffer extends ByteArrayOutputStream {

        private InputStream asInputStream() {
            return new ByteArrayInputStream(buf, 0, count);
        }
    }
}
