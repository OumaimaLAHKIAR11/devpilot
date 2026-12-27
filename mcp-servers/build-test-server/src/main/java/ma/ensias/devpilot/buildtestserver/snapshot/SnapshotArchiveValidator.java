package ma.ensias.devpilot.buildtestserver.snapshot;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.Duration;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.apache.commons.compress.archivers.zip.UnixStat;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.springframework.stereotype.Component;

@Component
public final class SnapshotArchiveValidator {

    private static final Pattern WINDOWS_DEVICE_NAME = Pattern.compile(
            "(?i)^(CON|PRN|AUX|NUL|COM[1-9\\u00b9\\u00b2\\u00b3]|LPT[1-9\\u00b9\\u00b2\\u00b3])(?:\\..*)?$"
    );
    private static final long DOS_VOLUME_LABEL = 0x08;
    private static final long DOS_DIRECTORY = 0x10;
    private static final long DOS_DEVICE = 0x40;
    private static final long DOS_REPARSE_POINT = 0x400;
    private static final int ZIP_UTF8_NAME_FLAG = 1 << 11;
    private static final int BUFFER_SIZE = 16_384;
    private static final Set<PosixFilePermission> PRIVATE_DIRECTORY_PERMISSIONS = Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE
    );
    private final SnapshotArchiveProperties properties;
    private final Path temporaryRoot;

    public SnapshotArchiveValidator(SnapshotArchiveProperties properties) {
        this(properties, Path.of(System.getProperty("java.io.tmpdir")));
    }

    SnapshotArchiveValidator(SnapshotArchiveProperties properties, Path temporaryRoot) {
        this.properties = properties;
        this.temporaryRoot = temporaryRoot;
    }

    public ValidatedSnapshot validate(WorkspaceSnapshot snapshot)
            throws SnapshotArchiveValidationException {
        validateConfiguration();
        long startedAt = System.nanoTime();
        long timeoutNanos = properties.getValidationTimeout().toNanos();
        checkDeadline(startedAt, timeoutNanos);

        if (snapshot == null) {
            throw new SnapshotArchiveValidationException(
                    SnapshotArchiveValidationException.Code.INVALID_MANIFEST
            );
        }
        SnapshotManifest manifest = snapshot.manifest();
        validateManifest(manifest, startedAt, timeoutNanos);

        Path privateDirectory = null;
        Path privateArchive = null;
        ZipFile zipFile = null;
        try {
            ArchiveCopy archiveCopy = copyArchive(snapshot, startedAt, timeoutNanos);
            privateDirectory = archiveCopy.directory();
            privateArchive = archiveCopy.archive();
            zipFile = ZipFile.builder().setPath(privateArchive).get();
            Map<String, SnapshotFileEntry> manifestEntries = manifestEntries(
                    manifest,
                    startedAt,
                    timeoutNanos
            );
            Map<String, ZipArchiveEntry> archiveEntries = archiveEntries(
                    zipFile,
                    manifestEntries,
                    startedAt,
                    timeoutNanos
            );
            validateContents(
                    zipFile,
                    manifestEntries,
                    archiveEntries,
                    startedAt,
                    timeoutNanos
            );
            checkDeadline(startedAt, timeoutNanos);
            return new ValidatedSnapshot(
                    manifest,
                    zipFile,
                    archiveEntries,
                    privateArchive,
                    privateDirectory,
                    properties.getMaximumFileBytes()
            );
        } catch (SnapshotArchiveValidationException exception) {
            cleanupAfterFailure(
                    zipFile,
                    privateArchive,
                    privateDirectory,
                    exception
            );
            throw exception;
        } catch (IOException | RuntimeException exception) {
            SnapshotArchiveValidationException invalidArchive =
                    new SnapshotArchiveValidationException(
                            SnapshotArchiveValidationException.Code.INVALID_ARCHIVE,
                            exception
                    );
            cleanupAfterFailure(
                    zipFile,
                    privateArchive,
                    privateDirectory,
                    invalidArchive
            );
            throw invalidArchive;
        }
    }

    private ArchiveCopy copyArchive(
            WorkspaceSnapshot snapshot,
            long startedAt,
            long timeoutNanos
    ) throws IOException, SnapshotArchiveValidationException {
        Path source = snapshot.archivePath();
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Snapshot archive is not a regular file");
        }

        Files.createDirectories(temporaryRoot);
        Path realTemporaryRoot = temporaryRoot.toRealPath();
        Path privateDirectory = createPrivateDirectory(realTemporaryRoot);
        Path privateArchive = privateDirectory.resolve("snapshot.zip");
        try {
            Files.createFile(privateArchive);
            long copiedBytes = 0;
            byte[] buffer = new byte[BUFFER_SIZE];
            try (InputStream input = Files.newInputStream(source);
                 OutputStream output = Files.newOutputStream(
                         privateArchive,
                         StandardOpenOption.WRITE,
                         StandardOpenOption.TRUNCATE_EXISTING
                 )) {
                int read;
                while ((read = input.read(buffer)) != -1) {
                    checkDeadline(startedAt, timeoutNanos);
                    if (read > snapshot.archiveSizeBytes() - copiedBytes) {
                        throw new IOException("Snapshot archive changed while copying");
                    }
                    output.write(buffer, 0, read);
                    copiedBytes += read;
                }
            }
            if (copiedBytes != snapshot.archiveSizeBytes()) {
                throw new IOException("Snapshot archive changed while copying");
            }
            return new ArchiveCopy(privateDirectory, privateArchive);
        } catch (IOException | RuntimeException | SnapshotArchiveValidationException exception) {
            cleanupCopyAfterFailure(privateArchive, privateDirectory, exception);
            throw exception;
        }
    }

    private static Path createPrivateDirectory(Path parent) throws IOException {
        try {
            return Files.createTempDirectory(
                    parent,
                    "devpilot-validated-snapshot-",
                    PosixFilePermissions.asFileAttribute(PRIVATE_DIRECTORY_PERMISSIONS)
            );
        } catch (UnsupportedOperationException exception) {
            Path directory = Files.createTempDirectory(
                    parent,
                    "devpilot-validated-snapshot-"
            );
            setPosixPermissionsIfSupported(directory, PRIVATE_DIRECTORY_PERMISSIONS);
            return directory;
        }
    }

    private static void setPosixPermissionsIfSupported(
            Path path,
            Set<PosixFilePermission> permissions
    ) throws IOException {
        try {
            Files.setPosixFilePermissions(path, permissions);
        } catch (UnsupportedOperationException ignored) {
            // The private directory remains unexposed and is owned by this handle.
        }
    }

    private static void cleanupCopyAfterFailure(
            Path archive,
            Path directory,
            Throwable primaryFailure
    ) {
        deleteOwnedCopyPath(archive, primaryFailure);
        deleteOwnedCopyPath(directory, primaryFailure);
    }

    private static void deleteOwnedCopyPath(Path path, Throwable primaryFailure) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException cleanupFailure) {
            primaryFailure.addSuppressed(cleanupFailure);
        }
    }

    private void validateConfiguration() throws SnapshotArchiveValidationException {
        Duration timeout = properties.getValidationTimeout();
        if (properties.getMaximumEntryCount() <= 0
                || properties.getMaximumFileBytes() < 0
                || properties.getMaximumExpandedBytes() < 0
                || timeout == null
                || timeout.isZero()
                || timeout.isNegative()) {
            throw new SnapshotArchiveValidationException(
                    SnapshotArchiveValidationException.Code.INVALID_CONFIGURATION
            );
        }
        try {
            timeout.toNanos();
        } catch (ArithmeticException exception) {
            throw new SnapshotArchiveValidationException(
                    SnapshotArchiveValidationException.Code.INVALID_CONFIGURATION,
                    exception
            );
        }
    }

    private void validateManifest(
            SnapshotManifest manifest,
            long startedAt,
            long timeoutNanos
    ) throws SnapshotArchiveValidationException {
        checkDeadline(startedAt, timeoutNanos);
        if (manifest == null
                || manifest.commitSha() == null
                || !manifest.commitSha().matches("[a-f0-9]{40}|[a-f0-9]{64}")
                || manifest.files() == null
                || manifest.files().size() > properties.getMaximumEntryCount()) {
            throw new SnapshotArchiveValidationException(
                    manifest != null && manifest.files() != null
                            && manifest.files().size() > properties.getMaximumEntryCount()
                            ? SnapshotArchiveValidationException.Code.SIZE_LIMIT_EXCEEDED
                            : SnapshotArchiveValidationException.Code.INVALID_MANIFEST
            );
        }

        for (SnapshotFileEntry file : manifest.files()) {
            checkDeadline(startedAt, timeoutNanos);
            if (file == null || file.sizeBytes() < 0
                    || file.sizeBytes() > properties.getMaximumFileBytes()
                    || !isValidSha256(file.sha256())) {
                throw new SnapshotArchiveValidationException(
                        file != null && file.sizeBytes() > properties.getMaximumFileBytes()
                                ? SnapshotArchiveValidationException.Code.SIZE_LIMIT_EXCEEDED
                                : SnapshotArchiveValidationException.Code.INVALID_MANIFEST
                );
            }
        }
    }

    private Map<String, SnapshotFileEntry> manifestEntries(
            SnapshotManifest manifest,
            long startedAt,
            long timeoutNanos
    ) throws SnapshotArchiveValidationException {
        Map<String, SnapshotFileEntry> byPath = new HashMap<>();
        Map<String, String> normalizedPaths = new HashMap<>();
        Set<String> allPaths = new HashSet<>();

        for (SnapshotFileEntry file : manifest.files()) {
            checkDeadline(startedAt, timeoutNanos);
            String path = validateRelativePath(file.path());
            String collisionKey = collisionKey(path);
            if (normalizedPaths.putIfAbsent(collisionKey, path) != null) {
                throw new SnapshotArchiveValidationException(
                        SnapshotArchiveValidationException.Code.DUPLICATE_PATH
                );
            }
            byPath.put(path, file);
            allPaths.add(collisionKey);
        }

        rejectFileDirectoryCollisions(byPath.keySet(), allPaths);
        return Map.copyOf(byPath);
    }

    private Map<String, ZipArchiveEntry> archiveEntries(
            ZipFile zipFile,
            Map<String, SnapshotFileEntry> manifestEntries,
            long startedAt,
            long timeoutNanos
    ) throws IOException, SnapshotArchiveValidationException {
        Enumeration<ZipArchiveEntry> entries = zipFile.getEntries();
        Map<String, ZipArchiveEntry> byPath = new HashMap<>();
        Set<String> exactNames = new HashSet<>();
        Set<String> collisionKeys = new HashSet<>();
        int count = 0;

        while (entries.hasMoreElements()) {
            checkDeadline(startedAt, timeoutNanos);
            ZipArchiveEntry entry = entries.nextElement();
            count++;
            if (count > properties.getMaximumEntryCount()) {
                throw new SnapshotArchiveValidationException(
                        SnapshotArchiveValidationException.Code.SIZE_LIMIT_EXCEEDED
                );
            }
            String decodedName = decodeZipEntryName(entry);
            boolean directory = entry.isDirectory();
            String path = directory
                    ? validateDirectoryPath(decodedName)
                    : validateRelativePath(decodedName);
            if (directory) {
                rejectUnsafeUnixType(entry, true);
                throw new SnapshotArchiveValidationException(
                        SnapshotArchiveValidationException.Code.ENTRY_MISMATCH
                );
            }
            if (!exactNames.add(path)) {
                throw new SnapshotArchiveValidationException(
                        SnapshotArchiveValidationException.Code.DUPLICATE_PATH
                );
            }
            if (!collisionKeys.add(collisionKey(path))) {
                throw new SnapshotArchiveValidationException(
                        SnapshotArchiveValidationException.Code.DUPLICATE_PATH
                );
            }
            rejectUnsafeUnixType(entry, false);
            if (!manifestEntries.containsKey(path)) {
                throw new SnapshotArchiveValidationException(
                        SnapshotArchiveValidationException.Code.ENTRY_MISMATCH
                );
            }
            byPath.put(path, entry);
        }

        if (!byPath.keySet().equals(manifestEntries.keySet())) {
            throw new SnapshotArchiveValidationException(
                    SnapshotArchiveValidationException.Code.ENTRY_MISMATCH
            );
        }
        rejectFileDirectoryCollisions(byPath.keySet(), collisionKeys);
        return Map.copyOf(byPath);
    }

    private static String decodeZipEntryName(ZipArchiveEntry entry)
            throws SnapshotArchiveValidationException {
        byte[] rawName = entry.getRawName();
        if (rawName == null
                || rawName.length == 0
                || (entry.getRawFlag() & ZIP_UTF8_NAME_FLAG) == 0) {
            throw new SnapshotArchiveValidationException(
                    SnapshotArchiveValidationException.Code.INVALID_PATH
            );
        }

        String decodedName;
        try {
            decodedName = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(rawName))
                    .toString();
        } catch (CharacterCodingException exception) {
            throw new SnapshotArchiveValidationException(
                    SnapshotArchiveValidationException.Code.INVALID_PATH,
                    exception
            );
        }
        if (!decodedName.equals(entry.getName())) {
            throw new SnapshotArchiveValidationException(
                    SnapshotArchiveValidationException.Code.INVALID_PATH
            );
        }
        return decodedName;
    }

    private static String validateDirectoryPath(String path)
            throws SnapshotArchiveValidationException {
        if (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return validateRelativePath(path);
    }

    private void validateContents(
            ZipFile zipFile,
            Map<String, SnapshotFileEntry> manifestEntries,
            Map<String, ZipArchiveEntry> archiveEntries,
            long startedAt,
            long timeoutNanos
    ) throws IOException, SnapshotArchiveValidationException {
        long totalExpandedBytes = 0;
        byte[] buffer = new byte[BUFFER_SIZE];

        for (Map.Entry<String, SnapshotFileEntry> item : manifestEntries.entrySet()) {
            checkDeadline(startedAt, timeoutNanos);
            SnapshotFileEntry expected = item.getValue();
            MessageDigest digest = sha256();
            long fileBytes = 0;
            try (InputStream input = zipFile.getInputStream(archiveEntries.get(item.getKey()))) {
                int read;
                while ((read = input.read(buffer)) != -1) {
                    checkDeadline(startedAt, timeoutNanos);
                    fileBytes = addBytes(fileBytes, read);
                    totalExpandedBytes = addBytes(totalExpandedBytes, read);
                    if (fileBytes > properties.getMaximumFileBytes()
                            || totalExpandedBytes > properties.getMaximumExpandedBytes()) {
                        throw new SnapshotArchiveValidationException(
                                SnapshotArchiveValidationException.Code.SIZE_LIMIT_EXCEEDED
                        );
                    }
                    digest.update(buffer, 0, read);
                }
            }
            if (fileBytes != expected.sizeBytes()) {
                throw new SnapshotArchiveValidationException(
                        SnapshotArchiveValidationException.Code.ENTRY_MISMATCH
                );
            }
            byte[] expectedDigest = HexFormat.of().parseHex(expected.sha256());
            if (!MessageDigest.isEqual(digest.digest(), expectedDigest)) {
                throw new SnapshotArchiveValidationException(
                        SnapshotArchiveValidationException.Code.CHECKSUM_MISMATCH
                );
            }
        }
    }

    private static void rejectUnsafeUnixType(
            ZipArchiveEntry entry,
            boolean directoryEntry
    )
            throws SnapshotArchiveValidationException {
        int platform = entry.getPlatform();
        if (platform == ZipArchiveEntry.PLATFORM_UNIX) {
            int type = entry.getUnixMode() & UnixStat.FILE_TYPE_FLAG;
            if (type == UnixStat.FILE_FLAG
                    || (directoryEntry && type == UnixStat.DIR_FLAG)) {
                return;
            }
            throw new SnapshotArchiveValidationException(
                    SnapshotArchiveValidationException.Code.UNSAFE_ENTRY_TYPE
            );
        }

        if (platform == ZipArchiveEntry.PLATFORM_FAT) {
            long dosAttributes = entry.getExternalAttributes();
            long nonDirectorySpecialAttributes = DOS_VOLUME_LABEL
                    | DOS_DEVICE
                    | DOS_REPARSE_POINT;
            if (directoryEntry
                    && (dosAttributes & nonDirectorySpecialAttributes) == 0) {
                return;
            }
            long specialAttributes = nonDirectorySpecialAttributes | DOS_DIRECTORY;
            if (!directoryEntry && (dosAttributes & specialAttributes) == 0) {
                return;
            }
        }

        throw new SnapshotArchiveValidationException(
                SnapshotArchiveValidationException.Code.UNSAFE_ENTRY_TYPE
        );
    }

    private static String validateRelativePath(String path)
            throws SnapshotArchiveValidationException {
        if (path == null || path.isBlank()
                || path.startsWith("/")
                || path.startsWith("\\")
                || path.contains("\\")
                || path.matches("^[a-zA-Z]:.*")) {
            throw new SnapshotArchiveValidationException(
                    SnapshotArchiveValidationException.Code.INVALID_PATH
            );
        }

        String normalized = Normalizer.normalize(path, Normalizer.Form.NFC);
        if (!normalized.equals(path)) {
            throw new SnapshotArchiveValidationException(
                    SnapshotArchiveValidationException.Code.INVALID_PATH
            );
        }
        String[] components = normalized.split("/", -1);
        for (String component : components) {
            if (component.isEmpty() || component.equals(".") || component.equals("..")
                    || component.endsWith(".") || component.endsWith(" ")
                    || containsUnsafeWindowsCharacters(component)
                    || isWindowsDeviceName(component)) {
                throw new SnapshotArchiveValidationException(
                        SnapshotArchiveValidationException.Code.INVALID_PATH
                );
            }
        }
        return normalized;
    }

    private static boolean isWindowsDeviceName(String component) {
        int extensionSeparator = component.indexOf('.');
        String baseName = extensionSeparator < 0
                ? component
                : component.substring(0, extensionSeparator);
        while (baseName.endsWith(".") || baseName.endsWith(" ")) {
            baseName = baseName.substring(0, baseName.length() - 1);
        }
        return WINDOWS_DEVICE_NAME.matcher(baseName).matches();
    }

    private static boolean containsUnsafeWindowsCharacters(String component) {
        for (int offset = 0; offset < component.length();) {
            int codePoint = component.codePointAt(offset);
            if (Character.isISOControl(codePoint)
                    || codePoint == '<' || codePoint == '>' || codePoint == ':'
                    || codePoint == '"' || codePoint == '|' || codePoint == '?'
                    || codePoint == '*') {
                return true;
            }
            offset += Character.charCount(codePoint);
        }
        return false;
    }

    private static String collisionKey(String path) {
        return Normalizer.normalize(path, Normalizer.Form.NFC)
                .toUpperCase(Locale.ROOT);
    }

    private static void rejectFileDirectoryCollisions(
            Set<String> filePaths,
            Set<String> collisionKeys
    ) throws SnapshotArchiveValidationException {
        Set<String> foldedFiles = new HashSet<>(collisionKeys);
        for (String path : filePaths) {
            int separator = path.indexOf('/');
            while (separator >= 0) {
                String parent = collisionKey(path.substring(0, separator));
                if (foldedFiles.contains(parent)) {
                    throw new SnapshotArchiveValidationException(
                            SnapshotArchiveValidationException.Code.DUPLICATE_PATH
                    );
                }
                separator = path.indexOf('/', separator + 1);
            }
        }
    }

    private static boolean isValidSha256(String value) {
        return value != null && value.matches("[a-f0-9]{64}");
    }

    private static long addBytes(long current, int added)
            throws SnapshotArchiveValidationException {
        try {
            return Math.addExact(current, added);
        } catch (ArithmeticException exception) {
            throw new SnapshotArchiveValidationException(
                    SnapshotArchiveValidationException.Code.SIZE_LIMIT_EXCEEDED,
                    exception
            );
        }
    }

    private static MessageDigest sha256() throws SnapshotArchiveValidationException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new SnapshotArchiveValidationException(
                    SnapshotArchiveValidationException.Code.INVALID_CONFIGURATION,
                    exception
            );
        }
    }

    private static void checkDeadline(long startedAt, long timeoutNanos)
            throws SnapshotArchiveValidationException {
        if (System.nanoTime() - startedAt >= timeoutNanos) {
            throw new SnapshotArchiveValidationException(
                    SnapshotArchiveValidationException.Code.TIMEOUT
            );
        }
    }

    private static void cleanupAfterFailure(
            ZipFile zipFile,
            Path archive,
            Path directory,
            Exception primaryFailure
    ) {
        if (zipFile != null) {
            try {
                zipFile.close();
            } catch (IOException cleanupFailure) {
                primaryFailure.addSuppressed(cleanupFailure);
            }
        }
        cleanupCopyAfterFailure(archive, directory, primaryFailure);
    }

    private record ArchiveCopy(Path directory, Path archive) {
    }
}
