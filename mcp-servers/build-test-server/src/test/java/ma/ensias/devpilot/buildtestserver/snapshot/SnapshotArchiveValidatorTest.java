package ma.ensias.devpilot.buildtestserver.snapshot;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;

import org.apache.commons.compress.archivers.zip.UnixStat;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnapshotArchiveValidatorTest {

    private static final String COMMIT_SHA = "b".repeat(40);

    @TempDir
    Path temporaryDirectory;

    @Test
    void validatesZipEntriesAgainstManifestAndKeepsReaderUntilExplicitClose()
            throws Exception {
        byte[] content = "snapshot data".getBytes(StandardCharsets.UTF_8);
        SnapshotFileEntry file = manifestEntry("src/main.txt", content);
        WorkspaceSnapshot workspaceSnapshot = snapshot(
                zip(part("src/main.txt", content)),
                List.of(file)
        );

        ValidatedSnapshot validated = validator().validate(workspaceSnapshot);
        assertEquals(COMMIT_SHA, validated.manifest().commitSha());
        try (InputStream entry = validated.openEntry(file)) {
            assertArrayEquals(content, entry.readAllBytes());
        }

        Path archive = workspaceSnapshot.archivePath();
        validated.close();
        assertTrue(Files.exists(archive));
        assertThrows(IllegalStateException.class, () -> validated.openEntry(file));
        validated.close();
        workspaceSnapshot.close();
        assertFalse(Files.exists(archive));
        assertEquals(0, countChildren(validationRoot()));
    }

    @Test
    void originalArchiveMutationAfterValidationDoesNotChangeConsumedEntry()
            throws Exception {
        byte[] originalContent = bytes("validated bytes");
        byte[] replacementContent = bytes("changed bytes!!");
        assertEquals(originalContent.length, replacementContent.length);
        SnapshotFileEntry file = manifestEntry("src/main.txt", originalContent);
        WorkspaceSnapshot workspaceSnapshot = snapshot(
                storedZip("src/main.txt", originalContent),
                List.of(file)
        );

        ValidatedSnapshot validated = validator().validate(workspaceSnapshot);
        Files.write(
                workspaceSnapshot.archivePath(),
                storedZip("src/main.txt", replacementContent)
        );
        try (InputStream entry = validated.openEntry(file)) {
            assertArrayEquals(originalContent, entry.readAllBytes());
        } finally {
            validated.close();
            workspaceSnapshot.close();
        }
        assertEquals(0, countChildren(validationRoot()));
    }

    @Test
    void closeRemovesPrivateCopyAndIsIdempotentAfterSuccessfulConsumption()
            throws Exception {
        byte[] content = bytes("snapshot data");
        SnapshotFileEntry file = manifestEntry("src/main.txt", content);
        WorkspaceSnapshot workspaceSnapshot = snapshot(
                zip(part("src/main.txt", content)),
                List.of(file)
        );
        ValidatedSnapshot validated = validator().validate(workspaceSnapshot);

        try (InputStream entry = validated.openEntry(file)) {
            assertArrayEquals(content, entry.readAllBytes());
        }
        assertEquals(1, countChildren(validationRoot()));
        validated.close();
        validated.close();

        assertEquals(0, countChildren(validationRoot()));
        assertTrue(Files.exists(workspaceSnapshot.archivePath()));
        workspaceSnapshot.close();
    }

    @Test
    void closeCleansPrivateCopyAfterEntryReadFailure() throws Exception {
        byte[] content = bytes("snapshot data");
        SnapshotFileEntry file = manifestEntry("src/main.txt", content);
        WorkspaceSnapshot workspaceSnapshot = snapshot(
                storedZip("src/main.txt", content),
                List.of(file)
        );
        ValidatedSnapshot validated = validator().validate(workspaceSnapshot);
        Path privateArchive = privateArchivePath();
        try {
            Files.write(
                    privateArchive,
                    storedZip("src/main.txt", bytes("changed data!"))
            );
            assertThrows(IOException.class, () -> {
                try (InputStream entry = validated.openEntry(file)) {
                    entry.readAllBytes();
                }
            });
        } finally {
            validated.close();
            workspaceSnapshot.close();
        }
        assertEquals(0, countChildren(validationRoot()));
    }

    @Test
    void rejectsDuplicateManifestPaths() throws Exception {
        byte[] content = bytes("x");
        SnapshotFileEntry file = manifestEntry("a.txt", content);
        assertInvalid(
                zip(part("a.txt", content)),
                List.of(file, file),
                SnapshotArchiveValidationException.Code.DUPLICATE_PATH,
                properties()
        );
    }

    @Test
    void rejectsDuplicateZipEntries() throws Exception {
        byte[] content = bytes("x");
        assertInvalid(
                zip(part("a.txt", content), part("a.txt", content)),
                List.of(manifestEntry("a.txt", content)),
                SnapshotArchiveValidationException.Code.DUPLICATE_PATH,
                properties()
        );
    }

    @Test
    void rejectsMissingAndUnexpectedEntries() throws Exception {
        byte[] content = bytes("x");
        assertInvalid(
                zip(),
                List.of(manifestEntry("a.txt", content)),
                SnapshotArchiveValidationException.Code.ENTRY_MISMATCH,
                properties()
        );
        assertInvalid(
                zip(part("unexpected.txt", content)),
                List.of(manifestEntry("a.txt", content)),
                SnapshotArchiveValidationException.Code.ENTRY_MISMATCH,
                properties()
        );
    }

    @Test
    void rejectsAbsoluteTraversalBackslashAndDrivePaths() throws Exception {
        byte[] content = bytes("x");
        for (String unsafePath : List.of(
                "/absolute.txt",
                "../escape.txt",
                "folder/../../escape.txt",
                "folder//file.txt",
                "folder/./file.txt",
                "C:relative.txt",
                "C:/absolute.txt",
                "nul" + (char) 0 + "byte.txt"
        )) {
            assertInvalid(
                    zip(part(unsafePath, content)),
                    List.of(manifestEntry("safe.txt", content)),
                    SnapshotArchiveValidationException.Code.INVALID_PATH,
                    properties()
            );
        }

        String backslashPath = "folder\\escape.txt";
        byte[] backslashArchive = rawStoredZipWithLiteralName(backslashPath, content);
        Path archivePath = temporaryDirectory.resolve("literal-backslash.zip");
        Files.write(archivePath, backslashArchive);
        try (ZipFile zipFile = ZipFile.builder().setPath(archivePath).get()) {
            var entries = zipFile.getEntries();
            assertTrue(entries.hasMoreElements());
            ZipArchiveEntry entry = entries.nextElement();
            assertEquals(backslashPath, entry.getName());
            assertArrayEquals(bytes(backslashPath), entry.getRawName());
            assertTrue(entry.getGeneralPurposeBit().usesUTF8ForNames());
            assertFalse(entries.hasMoreElements());
        }
        assertInvalid(
                backslashArchive,
                List.of(manifestEntry("safe.txt", content)),
                SnapshotArchiveValidationException.Code.INVALID_PATH,
                properties()
        );
    }

    @Test
    void rejectsReservedWindowsNamesAndControlCharacters() throws Exception {
        byte[] content = bytes("x");
        for (String unsafePath : List.of(
                "CON",
                "nul.txt",
                "CON .txt",
                "folder/COM1.log",
                "LPT\u00b9.txt",
                "bad\u0001name.txt",
                "trailingdot."
        )) {
            assertInvalid(
                    zip(part(unsafePath, content)),
                    List.of(manifestEntry("safe.txt", content)),
                    SnapshotArchiveValidationException.Code.INVALID_PATH,
                    properties()
            );
        }
    }

    @Test
    void rejectsCaseInsensitiveAndFileDirectoryPrefixCollisions() throws Exception {
        byte[] content = bytes("x");
        assertInvalid(
                zip(part("A.txt", content), part("a.txt", content)),
                List.of(
                        manifestEntry("A.txt", content),
                        manifestEntry("a.txt", content)
                ),
                SnapshotArchiveValidationException.Code.DUPLICATE_PATH,
                properties()
        );
        assertInvalid(
                zip(part("a", content), part("a/b", content)),
                List.of(
                        manifestEntry("a", content),
                        manifestEntry("a/b", content)
                ),
                SnapshotArchiveValidationException.Code.DUPLICATE_PATH,
                properties()
        );
        assertInvalid(
                zip(part("Folder/file.txt", content)),
                List.of(manifestEntry("folder/FILE.txt", content)),
                SnapshotArchiveValidationException.Code.ENTRY_MISMATCH,
                properties()
        );
    }

    @Test
    void rejectsIncorrectChecksumAndActualSizeMismatch() throws Exception {
        byte[] content = bytes("real bytes");
        SnapshotFileEntry incorrectHash = new SnapshotFileEntry(
                "a.txt",
                content.length,
                "0".repeat(64)
        );
        assertInvalid(
                zip(part("a.txt", content)),
                List.of(incorrectHash),
                SnapshotArchiveValidationException.Code.CHECKSUM_MISMATCH,
                properties()
        );

        SnapshotFileEntry incorrectSize = new SnapshotFileEntry(
                "a.txt",
                content.length + 1,
                sha256(content)
        );
        assertInvalid(
                zip(part("a.txt", content)),
                List.of(incorrectSize),
                SnapshotArchiveValidationException.Code.ENTRY_MISMATCH,
                properties()
        );
    }

    @Test
    void enforcesPerFileTotalExpandedAndEntryCountLimits() throws Exception {
        byte[] fourBytes = bytes("1234");
        assertInvalid(
                zip(part("a.txt", fourBytes)),
                List.of(manifestEntry("a.txt", fourBytes)),
                SnapshotArchiveValidationException.Code.SIZE_LIMIT_EXCEEDED,
                properties(10, 3, 100, Duration.ofMinutes(1))
        );
        assertInvalid(
                zip(part("a.txt", fourBytes), part("b.txt", fourBytes)),
                List.of(
                        manifestEntry("a.txt", fourBytes),
                        manifestEntry("b.txt", fourBytes)
                ),
                SnapshotArchiveValidationException.Code.SIZE_LIMIT_EXCEEDED,
                properties(10, 10, 7, Duration.ofMinutes(1))
        );
        assertInvalid(
                zip(part("a.txt", fourBytes), part("b.txt", fourBytes)),
                List.of(
                        manifestEntry("a.txt", fourBytes),
                        manifestEntry("b.txt", fourBytes)
                ),
                SnapshotArchiveValidationException.Code.SIZE_LIMIT_EXCEEDED,
                properties(1, 10, 100, Duration.ofMinutes(1))
        );
    }

    @Test
    void rejectsDirectoryEntriesAndUnsafeUnixFileTypes() throws Exception {
        byte[] content = bytes("x");
        byte[] directoryArchive = zip(part(
                "folder/",
                new byte[0],
                UnixStat.DIR_FLAG | 0755
        ));
        Path directoryArchivePath = temporaryDirectory.resolve("directory-entry.zip");
        Files.write(directoryArchivePath, directoryArchive);
        try (ZipFile zipFile = ZipFile.builder().setPath(directoryArchivePath).get()) {
            var entries = zipFile.getEntries();
            assertTrue(entries.hasMoreElements());
            ZipArchiveEntry entry = entries.nextElement();
            assertTrue(entry.isDirectory());
            assertEquals(
                    UnixStat.DIR_FLAG,
                    entry.getUnixMode() & UnixStat.FILE_TYPE_FLAG
            );
            assertFalse(entries.hasMoreElements());
        }
        assertInvalid(
                directoryArchive,
                List.of(),
                SnapshotArchiveValidationException.Code.ENTRY_MISMATCH,
                properties()
        );
        for (String unsafeDirectoryPath : List.of(
                "/absolute/",
                "../escape/",
                "folder/../../escape/",
                "folder//"
        )) {
            assertInvalid(
                    zip(part(
                            unsafeDirectoryPath,
                            new byte[0],
                            UnixStat.DIR_FLAG | 0755
                    )),
                    List.of(),
                    SnapshotArchiveValidationException.Code.INVALID_PATH,
                    properties()
            );
        }
        for (int unsafeMode : List.of(
                UnixStat.LINK_FLAG | 0777,
                0010000 | 0600,
                0020000 | 0600,
                0060000 | 0600,
                0140000 | 0600,
                0
        )) {
            assertInvalid(
                    zip(part("unsafe-entry", content, unsafeMode)),
                    List.of(manifestEntry("unsafe-entry", content)),
                    SnapshotArchiveValidationException.Code.UNSAFE_ENTRY_TYPE,
                    properties()
            );
        }
    }

    @Test
    void rejectsCorruptAndTruncatedArchives() throws Exception {
        byte[] content = bytes("content");
        byte[] validZip = zip(part("a.txt", content));
        for (int length : List.of(0, validZip.length / 2)) {
            byte[] truncated = java.util.Arrays.copyOf(validZip, length);
            assertInvalid(
                    truncated,
                    List.of(manifestEntry("a.txt", content)),
                    SnapshotArchiveValidationException.Code.INVALID_ARCHIVE,
                    properties()
            );
        }
    }

    @Test
    void enforcesValidationDeadline() throws Exception {
        byte[] content = bytes("x");
        assertInvalid(
                zip(part("a.txt", content)),
                List.of(manifestEntry("a.txt", content)),
                SnapshotArchiveValidationException.Code.TIMEOUT,
                properties(10, 10, 100, Duration.ofNanos(1))
        );
    }

    @Test
    void rejectsManifestEntryCountBeforeOpeningArchive() throws Exception {
        byte[] content = bytes("x");
        assertInvalid(
                zip(part("a.txt", content), part("b.txt", content)),
                List.of(
                        manifestEntry("a.txt", content),
                        manifestEntry("b.txt", content)
                ),
                SnapshotArchiveValidationException.Code.SIZE_LIMIT_EXCEEDED,
                properties(1, 10, 100, Duration.ofMinutes(1))
        );
    }

    private SnapshotArchiveValidator validator() {
        return new SnapshotArchiveValidator(properties(), validationRoot());
    }

    private Path validationRoot() {
        return temporaryDirectory.resolve("validated-snapshots");
    }

    private Path privateArchivePath() throws IOException {
        try (var directories = Files.list(validationRoot())) {
            Path directory = directories.findFirst().orElseThrow();
            return directory.resolve("snapshot.zip");
        }
    }

    private SnapshotArchiveProperties properties() {
        return properties(10_000, 10_000_000, 20_000_000, Duration.ofMinutes(1));
    }

    private static SnapshotArchiveProperties properties(
            int maximumEntries,
            long maximumFileBytes,
            long maximumExpandedBytes,
            Duration timeout
    ) {
        SnapshotArchiveProperties properties = new SnapshotArchiveProperties();
        properties.setMaximumEntryCount(maximumEntries);
        properties.setMaximumFileBytes(maximumFileBytes);
        properties.setMaximumExpandedBytes(maximumExpandedBytes);
        properties.setValidationTimeout(timeout);
        return properties;
    }

    private void assertInvalid(
            byte[] archiveBytes,
            List<SnapshotFileEntry> manifestEntries,
            SnapshotArchiveValidationException.Code expectedCode,
            SnapshotArchiveProperties properties
    ) throws Exception {
        WorkspaceSnapshot snapshot = snapshot(archiveBytes, manifestEntries);
        try {
            SnapshotArchiveValidationException exception = assertThrows(
                    SnapshotArchiveValidationException.class,
                    () -> new SnapshotArchiveValidator(properties, validationRoot())
                            .validate(snapshot)
            );
            assertEquals(expectedCode, exception.code());
        } finally {
            snapshot.close();
        }
        assertEquals(0, countChildren(validationRoot()));
    }

    private WorkspaceSnapshot snapshot(
            byte[] archiveBytes,
            List<SnapshotFileEntry> files
    ) throws IOException {
        Path ownedDirectory = Files.createDirectory(
                temporaryDirectory.resolve(UUID.randomUUID().toString())
        );
        Path archive = Files.write(ownedDirectory.resolve("snapshot.zip"), archiveBytes);
        return new WorkspaceSnapshot(
                new SnapshotManifest(COMMIT_SHA, files),
                ownedDirectory,
                archive,
                archiveBytes.length
        );
    }

    private static byte[] zip(ZipPart... parts) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipArchiveOutputStream output = new ZipArchiveOutputStream(bytes)) {
            for (ZipPart part : parts) {
                ZipArchiveEntry entry = new ZipArchiveEntry(part.name());
                entry.setUnixMode(part.unixMode() == null
                        ? UnixStat.FILE_FLAG | 0644
                        : part.unixMode());
                output.putArchiveEntry(entry);
                output.write(part.content());
                output.closeArchiveEntry();
            }
            output.finish();
        }
        return bytes.toByteArray();
    }

    private static byte[] rawStoredZipWithLiteralName(String name, byte[] content)
            throws IOException {
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        CRC32 crc = new CRC32();
        crc.update(content);

        ByteArrayOutputStream archive = new ByteArrayOutputStream();
        writeLittleEndianInt(archive, 0x04034b50L);
        writeLittleEndianShort(archive, 20);
        writeLittleEndianShort(archive, 0x0800);
        writeLittleEndianShort(archive, ZipEntry.STORED);
        writeLittleEndianShort(archive, 0);
        writeLittleEndianShort(archive, 0);
        writeLittleEndianInt(archive, crc.getValue());
        writeLittleEndianInt(archive, content.length);
        writeLittleEndianInt(archive, content.length);
        writeLittleEndianShort(archive, nameBytes.length);
        writeLittleEndianShort(archive, 0);
        archive.write(nameBytes);
        archive.write(content);

        int centralDirectoryOffset = archive.size();
        writeLittleEndianInt(archive, 0x02014b50L);
        writeLittleEndianShort(archive, (3 << 8) | 20);
        writeLittleEndianShort(archive, 20);
        writeLittleEndianShort(archive, 0x0800);
        writeLittleEndianShort(archive, ZipEntry.STORED);
        writeLittleEndianShort(archive, 0);
        writeLittleEndianShort(archive, 0);
        writeLittleEndianInt(archive, crc.getValue());
        writeLittleEndianInt(archive, content.length);
        writeLittleEndianInt(archive, content.length);
        writeLittleEndianShort(archive, nameBytes.length);
        writeLittleEndianShort(archive, 0);
        writeLittleEndianShort(archive, 0);
        writeLittleEndianShort(archive, 0);
        writeLittleEndianShort(archive, 0);
        writeLittleEndianInt(archive, Integer.toUnsignedLong(0100644 << 16));
        writeLittleEndianInt(archive, 0);
        archive.write(nameBytes);
        int centralDirectorySize = archive.size() - centralDirectoryOffset;

        writeLittleEndianInt(archive, 0x06054b50L);
        writeLittleEndianShort(archive, 0);
        writeLittleEndianShort(archive, 0);
        writeLittleEndianShort(archive, 1);
        writeLittleEndianShort(archive, 1);
        writeLittleEndianInt(archive, centralDirectorySize);
        writeLittleEndianInt(archive, centralDirectoryOffset);
        writeLittleEndianShort(archive, 0);
        return archive.toByteArray();
    }

    private static void writeLittleEndianShort(ByteArrayOutputStream output, int value) {
        output.write(value & 0xff);
        output.write((value >>> 8) & 0xff);
    }

    private static void writeLittleEndianInt(ByteArrayOutputStream output, long value) {
        output.write((int) (value & 0xff));
        output.write((int) ((value >>> 8) & 0xff));
        output.write((int) ((value >>> 16) & 0xff));
        output.write((int) ((value >>> 24) & 0xff));
    }

    private static byte[] storedZip(String name, byte[] content) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        CRC32 crc = new CRC32();
        crc.update(content);
        try (ZipArchiveOutputStream output = new ZipArchiveOutputStream(bytes)) {
            ZipArchiveEntry entry = new ZipArchiveEntry(name);
            entry.setUnixMode(UnixStat.FILE_FLAG | 0644);
            entry.setMethod(ZipEntry.STORED);
            entry.setSize(content.length);
            entry.setCompressedSize(content.length);
            entry.setCrc(crc.getValue());
            output.putArchiveEntry(entry);
            output.write(content);
            output.closeArchiveEntry();
            output.finish();
        }
        return bytes.toByteArray();
    }

    private static ZipPart part(String name, byte[] content) {
        return new ZipPart(name, content, null);
    }

    private static ZipPart part(String name, byte[] content, int unixMode) {
        return new ZipPart(name, content, unixMode);
    }

    private static SnapshotFileEntry manifestEntry(String path, byte[] content) {
        return new SnapshotFileEntry(path, content.length, sha256(content));
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(content)
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static long countChildren(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return 0;
        }
        try (var children = Files.list(directory)) {
            return children.count();
        }
    }

    private record ZipPart(String name, byte[] content, Integer unixMode) {
    }
}
