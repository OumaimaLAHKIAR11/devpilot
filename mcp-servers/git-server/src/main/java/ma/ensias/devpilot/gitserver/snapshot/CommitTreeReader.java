package ma.ensias.devpilot.gitserver.snapshot;

import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

@Component
public class CommitTreeReader {

    private static final Pattern FULL_COMMIT_SHA =
            Pattern.compile("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}");
    private static final int MAX_TREE_METADATA_BYTES = 16 * 1024 * 1024;

    private final SnapshotLimits limits;
    private final GitCommandRunner git;

    public CommitTreeReader(SnapshotLimits limits) {
        this.limits = limits;
        this.git = new GitCommandRunner();
    }

    CommitSnapshot read(Path repository, String commitSha, Instant deadline) {
        if (commitSha == null || !FULL_COMMIT_SHA.matcher(commitSha).matches()) {
            throw new SnapshotExportException(SnapshotErrorCode.INVALID_REQUEST);
        }

        GitCommandRunner.CommandOutput objectType = git.execute(
                repository,
                List.of("cat-file", "-t", commitSha),
                null,
                32,
                deadline
        );
        if (objectType.exitCode() != 0 || !objectType.text().trim().equals("commit")) {
            throw new SnapshotExportException(SnapshotErrorCode.COMMIT_NOT_FOUND);
        }

        GitCommandRunner.CommandOutput verified = git.execute(
                repository,
                List.of("rev-parse", "--verify", "--end-of-options", commitSha),
                null,
                128,
                deadline
        );
        if (verified.exitCode() != 0) {
            throw new SnapshotExportException(SnapshotErrorCode.COMMIT_NOT_FOUND);
        }

        String canonicalSha = verified.text().trim().toLowerCase(Locale.ROOT);
        if (!canonicalSha.equals(commitSha.toLowerCase(Locale.ROOT))) {
            throw new SnapshotExportException(SnapshotErrorCode.COMMIT_NOT_FOUND);
        }
        if (!FULL_COMMIT_SHA.matcher(canonicalSha).matches()) {
            throw new SnapshotExportException(SnapshotErrorCode.COMMIT_NOT_FOUND);
        }

        GitCommandRunner.CommandOutput tree = git.execute(
                repository,
                List.of("ls-tree", "-r", "-z", "--full-tree", canonicalSha),
                null,
                MAX_TREE_METADATA_BYTES,
                deadline
        );
        if (tree.exitCode() != 0) {
            throw new SnapshotExportException(SnapshotErrorCode.COMMIT_NOT_FOUND);
        }

        List<TreeObject> objects = parseTree(
                tree.bytes(),
                repository,
                deadline
        );
        if (objects.size() > limits.maximumFileCount()) {
            throw new SnapshotExportException(
                    SnapshotErrorCode.SNAPSHOT_LIMIT_EXCEEDED
            );
        }
        return new CommitSnapshot(canonicalSha, objects);
    }

    void streamBlob(
            Path repository,
            TreeObject object,
            java.io.OutputStream destination,
            Instant deadline
    ) {
        git.streamBlob(
                repository,
                object.objectId(),
                object.sizeBytes(),
                destination,
                deadline
        );
    }

    private List<TreeObject> parseTree(
            byte[] bytes,
            Path repository,
            Instant deadline
    ) {
        List<TreeObject> entries = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] != 0) {
                continue;
            }
            if (i == start) {
                throw new SnapshotExportException(SnapshotErrorCode.COMMIT_NOT_FOUND);
            }

            String record = decode(Arrays.copyOfRange(bytes, start, i));
            int separator = record.indexOf('\t');
            if (separator <= 0) {
                throw new SnapshotExportException(SnapshotErrorCode.COMMIT_NOT_FOUND);
            }
            String[] metadata = record.substring(0, separator).split(" ");
            if (metadata.length != 3) {
                throw new SnapshotExportException(SnapshotErrorCode.COMMIT_NOT_FOUND);
            }

            String path = record.substring(separator + 1);
            validateGitPath(path);
            String mode = metadata[0];
            String type = metadata[1];
            String objectId = metadata[2];

            if (mode.equals("120000") || mode.equals("160000")) {
                throw new SnapshotExportException(
                        SnapshotErrorCode.UNSUPPORTED_ENTRY
                );
            }
            if (pathHasGitMetadataComponent(path)) {
                start = i + 1;
                continue;
            }
            if (!mode.equals("100644") && !mode.equals("100755")
                    || !type.equals("blob")
                    || !objectId.matches("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")) {
                throw new SnapshotExportException(
                        SnapshotErrorCode.UNSUPPORTED_ENTRY
                );
            }

            entries.add(new TreeObject(path, objectId.toLowerCase(Locale.ROOT), -1));
            start = i + 1;
        }
        if (start != bytes.length) {
            throw new SnapshotExportException(SnapshotErrorCode.COMMIT_NOT_FOUND);
        }
        if (entries.size() > limits.maximumFileCount()) {
            throw new SnapshotExportException(
                    SnapshotErrorCode.SNAPSHOT_LIMIT_EXCEEDED
            );
        }
        return resolveSizes(entries, repository, deadline);
    }

    private List<TreeObject> resolveSizes(
            List<TreeObject> entries,
            Path repository,
            Instant deadline
    ) {
        if (entries.isEmpty()) {
            return List.of();
        }

        StringBuilder objectIds = new StringBuilder(entries.size() * 42);
        for (TreeObject entry : entries) {
            objectIds.append(entry.objectId()).append('\n');
        }

        GitCommandRunner.CommandOutput checked = git.execute(
                repository,
                List.of(
                        "cat-file",
                        "--batch-check=%(objectname) %(objecttype) %(objectsize)"
                ),
                objectIds.toString().getBytes(StandardCharsets.US_ASCII),
                MAX_TREE_METADATA_BYTES,
                deadline
        );
        if (checked.exitCode() != 0) {
            throw new SnapshotExportException(SnapshotErrorCode.COMMIT_NOT_FOUND);
        }

        String[] lines = checked.text().split("\n", -1);
        if (lines.length != entries.size() + 1 || !lines[lines.length - 1].isEmpty()) {
            throw new SnapshotExportException(SnapshotErrorCode.COMMIT_NOT_FOUND);
        }

        List<TreeObject> sized = new ArrayList<>(entries.size());
        long totalSize = 0;
        try {
            for (int i = 0; i < entries.size(); i++) {
                String[] fields = lines[i].trim().split(" ");
                if (fields.length != 3
                        || !fields[0].equalsIgnoreCase(entries.get(i).objectId())
                        || !fields[1].equals("blob")) {
                    throw new SnapshotExportException(
                            SnapshotErrorCode.COMMIT_NOT_FOUND
                    );
                }

                long size = Long.parseLong(fields[2]);
                if (size < 0 || size > limits.maximumFileSizeBytes()) {
                    throw new SnapshotExportException(
                            SnapshotErrorCode.SNAPSHOT_LIMIT_EXCEEDED
                    );
                }
                totalSize = Math.addExact(totalSize, size);
                if (totalSize > limits.maximumTotalSizeBytes()) {
                    throw new SnapshotExportException(
                            SnapshotErrorCode.SNAPSHOT_LIMIT_EXCEEDED
                    );
                }
                sized.add(entries.get(i).withSize(size));
            }
        } catch (NumberFormatException | ArithmeticException e) {
            throw new SnapshotExportException(
                    SnapshotErrorCode.SNAPSHOT_LIMIT_EXCEEDED,
                    e
            );
        }
        return List.copyOf(sized);
    }

    static void validateGitPath(String path) {
        if (path.isEmpty() || path.startsWith("/") || path.contains("\\")
                || path.matches("^[a-zA-Z]:.*")) {
            throw new SnapshotExportException(
                    SnapshotErrorCode.UNSUPPORTED_ENTRY
            );
        }
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")
                    || part.contains(":")) {
                throw new SnapshotExportException(
                        SnapshotErrorCode.UNSUPPORTED_ENTRY
                );
            }
        }
    }

    private static boolean pathHasGitMetadataComponent(String path) {
        return Arrays.stream(path.split("/"))
                .anyMatch(component -> component.equals(".git"));
    }

    private static String decode(byte[] record) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(record))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new SnapshotExportException(
                    SnapshotErrorCode.UNSUPPORTED_ENTRY,
                    e
            );
        }
    }

    record TreeObject(String path, String objectId, long sizeBytes) {
        public TreeObject withSize(long size) {
            return new TreeObject(path, objectId, size);
        }
    }

    record CommitSnapshot(String commitSha, List<TreeObject> objects) {
        public CommitSnapshot {
            objects = List.copyOf(objects);
        }
    }
}
