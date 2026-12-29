package ma.ensias.devpilot.buildtestserver.snapshot;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.text.Normalizer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.LongSupplier;

import org.springframework.stereotype.Component;

@Component
public final class RunWorkspaceManager {

    private static final int WINDOWS_MAX_PATH_CHARS = 259;
    private static final String WINDOWS_DEVICE_NAME =
            "(?i)^(CON|PRN|AUX|NUL|CONIN\\$|CONOUT\\$|COM[1-9\\u00b9\\u00b2\\u00b3]|LPT[1-9\\u00b9\\u00b2\\u00b3])(?:\\..*)?$";
    private static final Set<PosixFilePermission> PRIVATE_DIRECTORY_PERMISSIONS = Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE
    );
    private static final Set<PosixFilePermission> PRIVATE_FILE_PERMISSIONS = Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE
    );

    private final RunWorkspaceProperties properties;
    private final SnapshotArchiveProperties archiveProperties;
    private final RunWorkspaceTreeCleaner treeCleaner;
    private final LongSupplier nanoTime;
    private final EntryCopier entryCopier;
    private final Semaphore materializationSlots;
    private final Object reservationLock = new Object();
    private final Map<UUID, Long> reservations = new java.util.HashMap<>();
    private final Map<UUID, Path> failedRollbacks = new java.util.HashMap<>();
    private long reservedBytes;

    public RunWorkspaceManager(
            RunWorkspaceProperties properties,
            SnapshotArchiveProperties archiveProperties
    ) {
        this(
                properties,
                archiveProperties,
                RunWorkspaceTreeCleaner.DEFAULT,
                System::nanoTime,
                ValidatedSnapshot::copyEntryTo
        );
    }

    RunWorkspaceManager(
            RunWorkspaceProperties properties,
            SnapshotArchiveProperties archiveProperties,
            RunWorkspaceTreeCleaner treeCleaner
    ) {
        this(
                properties,
                archiveProperties,
                treeCleaner,
                System::nanoTime,
                ValidatedSnapshot::copyEntryTo
        );
    }

    RunWorkspaceManager(
            RunWorkspaceProperties properties,
            SnapshotArchiveProperties archiveProperties,
            RunWorkspaceTreeCleaner treeCleaner,
            LongSupplier nanoTime,
            EntryCopier entryCopier
    ) {
        this.properties = properties;
        this.archiveProperties = archiveProperties;
        this.treeCleaner = treeCleaner;
        this.nanoTime = nanoTime;
        this.entryCopier = entryCopier;
        validateConfiguration(properties, archiveProperties, treeCleaner, nanoTime, entryCopier);
        this.materializationSlots = new Semaphore(
                properties.getMaximumConcurrentMaterializations()
        );
    }

    public RunWorkspace materialize(ValidatedSnapshot snapshot)
            throws RunWorkspaceException {
        if (snapshot == null) {
            throw new RunWorkspaceException(RunWorkspaceException.Code.INVALID_SNAPSHOT);
        }
        if (!materializationSlots.tryAcquire()) {
            throw new RunWorkspaceException(RunWorkspaceException.Code.CAPACITY_EXCEEDED);
        }

        UUID reservationId = null;
        Path stagingDirectory = null;
        long deadlineNanos = deadlineAfter(properties.getExtractionTimeout(), nanoTime);
        try {
            List<SnapshotFileEntry> files = snapshot.manifest().files();
            long declaredBytes = preflight(files, deadlineNanos);
            reservationId = reserve(declaredBytes);
            Path trustedRoot = prepareRoot();
            stagingDirectory = createPrivateDirectory(trustedRoot);
            Path publishedDirectory = trustedRoot.resolve("run-" + UUID.randomUUID());

            long copiedBytes = 0;
            for (SnapshotFileEntry file : files) {
                checkDeadline(deadlineNanos);
                Path destination = resolveFilePath(stagingDirectory, file.path());
                validateAbsolutePathLength(destination.toAbsolutePath().toString(),
                        isWindowsDeployment());
                validateAbsolutePathLength(
                        publishedDirectory.resolve(file.path()).toAbsolutePath().toString(),
                        isWindowsDeployment()
                );
                Path parent = destination.getParent();
                createDirectoriesSafely(stagingDirectory, parent);
                if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Output path already exists");
                }
                Path partial = parent.resolve(
                        ".devpilot-" + UUID.randomUUID() + ".part"
                );
                validateAbsolutePathLength(
                        partial.toAbsolutePath().toString(),
                        isWindowsDeployment()
                );
                long remainingBytes = properties.getMaximumRunBytes() - copiedBytes;
                long maximumFileBytes = Math.min(
                        archiveProperties.getMaximumFileBytes(),
                        remainingBytes
                );
                long actualBytes;
                try (OutputStream output = Files.newOutputStream(
                        partial,
                        StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE,
                        LinkOption.NOFOLLOW_LINKS
                )) {
                    actualBytes = entryCopier.copy(
                            snapshot,
                            file,
                            output,
                            maximumFileBytes,
                            deadlineNanos
                    );
                }
                setPrivateFilePermissions(partial);
                if (actualBytes != file.sizeBytes()) {
                    throw new IOException("Extracted file size differs from its manifest");
                }
                copiedBytes = safeAdd(copiedBytes, actualBytes);
                if (copiedBytes > properties.getMaximumRunBytes()
                        || copiedBytes > archiveProperties.getMaximumExpandedBytes()) {
                    throw new IOException("Extracted data exceeds configured limits");
                }
                checkDeadline(deadlineNanos);
                if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Output path already exists");
                }
                Files.move(partial, destination);
            }

            checkDeadline(deadlineNanos);
            if (Files.exists(publishedDirectory, LinkOption.NOFOLLOW_LINKS)) {
                throw new RunWorkspaceException(
                        RunWorkspaceException.Code.PUBLICATION_FAILED
                );
            }
            UUID retainedReservationId = reservationId;
            RunWorkspace workspace = new RunWorkspace(
                    trustedRoot,
                    publishedDirectory,
                    () -> releaseReservation(retainedReservationId),
                    treeCleaner,
                    properties.getOperationCloseWaitTimeout()
            );
            try {
                Files.move(
                        stagingDirectory,
                        publishedDirectory,
                        StandardCopyOption.ATOMIC_MOVE
                );
            } catch (AtomicMoveNotSupportedException exception) {
                throw new RunWorkspaceException(
                        RunWorkspaceException.Code.PUBLICATION_FAILED,
                        exception
                );
            } catch (IOException exception) {
                throw new RunWorkspaceException(
                        RunWorkspaceException.Code.PUBLICATION_FAILED,
                        exception
                );
            }
            return workspace;
        } catch (RunWorkspaceException exception) {
            rollback(stagingDirectory, reservationId, exception);
            throw exception;
        } catch (IOException | RuntimeException exception) {
            RunWorkspaceException failure = new RunWorkspaceException(
                    RunWorkspaceException.Code.EXTRACTION_FAILED,
                    exception
            );
            rollback(stagingDirectory, reservationId, failure);
            throw failure;
        } finally {
            materializationSlots.release();
        }
    }

    private long preflight(List<SnapshotFileEntry> files, long deadlineNanos)
            throws RunWorkspaceException {
        if (files.size() > archiveProperties.getMaximumEntryCount()) {
            throw new RunWorkspaceException(RunWorkspaceException.Code.LIMIT_EXCEEDED);
        }
        long total = 0;
        Set<String> paths = new HashSet<>();
        Set<String> foldedPaths = new HashSet<>();
        for (SnapshotFileEntry file : files) {
            checkDeadline(deadlineNanos);
            List<String> components = validateRelativePath(file.path());
            String path = String.join("/", components);
            if (!paths.add(path)
                    || !foldedPaths.add(collisionKey(path))) {
                throw new RunWorkspaceException(RunWorkspaceException.Code.INVALID_PATH);
            }
            if (file.sizeBytes() > archiveProperties.getMaximumFileBytes()) {
                throw new RunWorkspaceException(RunWorkspaceException.Code.LIMIT_EXCEEDED);
            }
            total = safeAdd(total, file.sizeBytes());
            if (total > properties.getMaximumRunBytes()
                    || total > archiveProperties.getMaximumExpandedBytes()) {
                throw new RunWorkspaceException(RunWorkspaceException.Code.LIMIT_EXCEEDED);
            }
        }
        rejectFileDirectoryCollisions(paths);
        return total;
    }

    private List<String> validateRelativePath(String path)
            throws RunWorkspaceException {
        if (path == null || path.isBlank()
                || path.startsWith("/")
                || path.startsWith("\\")
                || path.contains("\\")
                || path.matches("^[a-zA-Z]:.*")
                || !Normalizer.normalize(path, Normalizer.Form.NFC).equals(path)
                || path.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                > properties.getMaximumRelativePathBytes()) {
            throw new RunWorkspaceException(RunWorkspaceException.Code.INVALID_PATH);
        }

        String[] components = path.split("/", -1);
        if (components.length > properties.getMaximumPathDepth()) {
            throw new RunWorkspaceException(RunWorkspaceException.Code.INVALID_PATH);
        }
        List<String> result = new ArrayList<>(components.length);
        for (String component : components) {
            if (component.isEmpty()
                    || component.equals(".")
                    || component.equals("..")
                    || component.endsWith(".")
                    || component.endsWith(" ")
                    || component.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                    > properties.getMaximumComponentBytes()
                    || containsUnsafeCharacter(component)
                    || isWindowsDeviceName(component)) {
                throw new RunWorkspaceException(RunWorkspaceException.Code.INVALID_PATH);
            }
            result.add(component);
        }
        return List.copyOf(result);
    }

    private static boolean containsUnsafeCharacter(String component) {
        for (int offset = 0; offset < component.length();) {
            char current = component.charAt(offset);
            if (Character.isHighSurrogate(current)) {
                if (offset + 1 >= component.length()
                        || !Character.isLowSurrogate(component.charAt(offset + 1))) {
                    return true;
                }
            } else if (Character.isLowSurrogate(current)) {
                return true;
            }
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

    private static boolean isWindowsDeviceName(String component) {
        int dot = component.indexOf('.');
        String baseName = (dot < 0 ? component : component.substring(0, dot)).stripTrailing();
        return baseName.matches(WINDOWS_DEVICE_NAME);
    }

    private static String collisionKey(String path) {
        return Normalizer.normalize(path, Normalizer.Form.NFC)
                .toUpperCase(Locale.ROOT);
    }

    private static void rejectFileDirectoryCollisions(Set<String> paths)
            throws RunWorkspaceException {
        Set<String> foldedPaths = new HashSet<>();
        for (String path : paths) {
            foldedPaths.add(collisionKey(path));
        }
        for (String path : paths) {
            int separator = path.indexOf('/');
            while (separator >= 0) {
                if (foldedPaths.contains(collisionKey(path.substring(0, separator)))) {
                    throw new RunWorkspaceException(RunWorkspaceException.Code.INVALID_PATH);
                }
                separator = path.indexOf('/', separator + 1);
            }
        }
    }

    private Path resolveFilePath(Path stagingDirectory, String path)
            throws IOException, RunWorkspaceException {
        Path destination = stagingDirectory;
        for (String component : validateRelativePath(path)) {
            destination = destination.resolve(component);
            if (!destination.normalize().startsWith(stagingDirectory)) {
                throw new RunWorkspaceException(RunWorkspaceException.Code.INVALID_PATH);
            }
        }
        return destination;
    }

    private static void createDirectoriesSafely(Path root, Path parent)
            throws IOException {
        Path current = root;
        for (Path component : root.relativize(parent)) {
            current = current.resolve(component);
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(current)
                        || !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Unsafe output parent directory");
                }
            } else {
                Files.createDirectory(current);
            }
        }
    }

    private Path prepareRoot() throws IOException, RunWorkspaceException {
        Path configuredRoot = properties.getRoot().toAbsolutePath().normalize();
        if (Files.isSymbolicLink(configuredRoot)) {
            throw new RunWorkspaceException(RunWorkspaceException.Code.INVALID_CONFIGURATION);
        }
        Files.createDirectories(configuredRoot);
        Path trustedRoot = configuredRoot.toRealPath();
        if (!Files.isDirectory(trustedRoot, LinkOption.NOFOLLOW_LINKS)) {
            throw new RunWorkspaceException(RunWorkspaceException.Code.INVALID_CONFIGURATION);
        }
        return trustedRoot;
    }

    private static Path createPrivateDirectory(Path parent) throws IOException {
        return createPrivateDirectory(
                parent,
                RunWorkspaceManager::setPrivateDirectoryPermissions,
                RunWorkspaceTreeCleaner.DEFAULT
        );
    }

    static Path createPrivateDirectory(
            Path parent,
            DirectoryPermissionSetter permissionSetter,
            RunWorkspaceTreeCleaner cleaner
    ) throws IOException {
        Path directory;
        try {
            directory = Files.createTempDirectory(
                    parent,
                    ".run-staging-",
                    PosixFilePermissions.asFileAttribute(PRIVATE_DIRECTORY_PERMISSIONS)
            );
        } catch (UnsupportedOperationException exception) {
            directory = Files.createTempDirectory(parent, ".run-staging-");
        }
        try {
            permissionSetter.set(directory);
            return directory;
        } catch (UnsupportedOperationException ignored) {
            return directory;
        } catch (IOException | RuntimeException primaryFailure) {
            try {
                cleaner.delete(directory);
            } catch (IOException | RuntimeException cleanupFailure) {
                primaryFailure.addSuppressed(cleanupFailure);
            }
            throw primaryFailure;
        }
    }

    private static void setPrivateDirectoryPermissions(Path directory) throws IOException {
        Files.setPosixFilePermissions(directory, PRIVATE_DIRECTORY_PERMISSIONS);
    }

    private static void setPrivateFilePermissions(Path file) throws IOException {
        try {
            Files.setPosixFilePermissions(file, PRIVATE_FILE_PERMISSIONS);
        } catch (UnsupportedOperationException ignored) {
            // The file inherits platform-specific permissions.
        }
    }

    private UUID reserve(long bytes) throws RunWorkspaceException {
        synchronized (reservationLock) {
            retryFailedRollbacks();
            long next;
            try {
                next = Math.addExact(reservedBytes, bytes);
            } catch (ArithmeticException exception) {
                throw new RunWorkspaceException(
                        RunWorkspaceException.Code.LIMIT_EXCEEDED,
                        exception
                );
            }
            if (next > properties.getMaximumAggregateBytes()) {
                throw new RunWorkspaceException(RunWorkspaceException.Code.LIMIT_EXCEEDED);
            }
            UUID id = UUID.randomUUID();
            reservations.put(id, bytes);
            reservedBytes = next;
            return id;
        }
    }

    private void retryFailedRollbacks() throws RunWorkspaceException {
        var iterator = failedRollbacks.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, Path> failed = iterator.next();
            try {
                treeCleaner.delete(failed.getValue());
                Long bytes = reservations.remove(failed.getKey());
                if (bytes != null) {
                    reservedBytes -= bytes;
                }
                iterator.remove();
            } catch (IOException | RuntimeException exception) {
                throw new RunWorkspaceException(
                        RunWorkspaceException.Code.CLEANUP_FAILED,
                        exception
                );
            }
        }
    }

    private void releaseReservation(UUID id) {
        synchronized (reservationLock) {
            Long bytes = reservations.remove(id);
            if (bytes != null) {
                reservedBytes -= bytes;
            }
        }
    }

    private void rollback(
            Path stagingDirectory,
            UUID reservationId,
            Throwable primaryFailure
    ) {
        if (reservationId == null) {
            return;
        }
        if (stagingDirectory == null) {
            releaseReservation(reservationId);
            return;
        }
        try {
            treeCleaner.delete(stagingDirectory);
            releaseReservation(reservationId);
        } catch (IOException | RuntimeException cleanupFailure) {
            primaryFailure.addSuppressed(cleanupFailure);
            synchronized (reservationLock) {
                failedRollbacks.put(reservationId, stagingDirectory);
            }
        }
    }

    private static long safeAdd(long left, long right) throws RunWorkspaceException {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException exception) {
            throw new RunWorkspaceException(
                    RunWorkspaceException.Code.LIMIT_EXCEEDED,
                    exception
            );
        }
    }

    private static long deadlineAfter(Duration timeout, LongSupplier nanoTime)
            throws RunWorkspaceException {
        try {
            return nanoTime.getAsLong() + timeout.toNanos();
        } catch (ArithmeticException exception) {
            throw new RunWorkspaceException(
                    RunWorkspaceException.Code.INVALID_CONFIGURATION,
                    exception
            );
        }
    }

    private void checkDeadline(long deadlineNanos) throws RunWorkspaceException {
        if (nanoTime.getAsLong() - deadlineNanos >= 0) {
            throw new RunWorkspaceException(RunWorkspaceException.Code.EXTRACTION_FAILED);
        }
    }

    static void validateAbsolutePathLength(String absolutePath, boolean windowsDeployment)
            throws RunWorkspaceException {
        if (windowsDeployment && absolutePath.length() > WINDOWS_MAX_PATH_CHARS) {
            throw new RunWorkspaceException(RunWorkspaceException.Code.INVALID_PATH);
        }
    }

    private static boolean isWindowsDeployment() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    @FunctionalInterface
    interface DirectoryPermissionSetter {
        void set(Path directory) throws IOException;
    }

    @FunctionalInterface
    interface EntryCopier {
        long copy(
                ValidatedSnapshot snapshot,
                SnapshotFileEntry file,
                OutputStream destination,
                long maximumBytes,
                long deadlineNanos
        ) throws IOException;
    }

    private static void validateConfiguration(
            RunWorkspaceProperties properties,
            SnapshotArchiveProperties archiveProperties,
            RunWorkspaceTreeCleaner treeCleaner,
            LongSupplier nanoTime,
            EntryCopier entryCopier
    ) {
        if (properties == null || archiveProperties == null || treeCleaner == null
                || nanoTime == null || entryCopier == null) {
            throw new IllegalArgumentException("Run workspace configuration is required");
        }
        Duration timeout = properties.getExtractionTimeout();
        if (properties.getRoot() == null
                || treeCleaner == null
                || timeout == null
                || timeout.isZero()
                || timeout.isNegative()
                || properties.getOperationCloseWaitTimeout() == null
                || properties.getOperationCloseWaitTimeout().isZero()
                || properties.getOperationCloseWaitTimeout().isNegative()
                || properties.getMaximumPathDepth() <= 0
                || properties.getMaximumComponentBytes() <= 0
                || properties.getMaximumRelativePathBytes() <= 0
                || properties.getMaximumConcurrentMaterializations() <= 0
                || properties.getMaximumRunBytes() <= 0
                || properties.getMaximumAggregateBytes() <= 0
                || archiveProperties.getMaximumEntryCount() <= 0
                || archiveProperties.getMaximumFileBytes() < 0
                || archiveProperties.getMaximumExpandedBytes() < 0) {
            throw new IllegalArgumentException("Invalid run workspace configuration");
        }
        try {
            timeout.toNanos();
            properties.getOperationCloseWaitTimeout().toNanos();
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("Invalid run workspace timeout", exception);
        }
    }
}
