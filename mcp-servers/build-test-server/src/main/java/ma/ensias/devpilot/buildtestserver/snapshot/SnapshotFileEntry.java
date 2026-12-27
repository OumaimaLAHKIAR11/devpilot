package ma.ensias.devpilot.buildtestserver.snapshot;

import java.util.Objects;

public record SnapshotFileEntry(String path, long sizeBytes, String sha256) {

    public SnapshotFileEntry {
        if (path == null || path.isBlank()
                || path.startsWith("/")
                || path.contains("\\")
                || path.matches("^[a-zA-Z]:.*")
                || sizeBytes < 0
                || sha256 == null
                || !sha256.matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("Invalid snapshot file entry");
        }
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")
                    || part.contains(":")) {
                throw new IllegalArgumentException("Invalid snapshot file path");
            }
        }
    }
}
