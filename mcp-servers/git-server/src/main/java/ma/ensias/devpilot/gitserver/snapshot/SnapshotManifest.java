package ma.ensias.devpilot.gitserver.snapshot;

import java.util.Comparator;
import java.util.List;

public record SnapshotManifest(
        String commitSha,
        List<SnapshotFileEntry> files
) {
    public SnapshotManifest {
        if (commitSha == null
                || !commitSha.matches("[a-f0-9]{40}|[a-f0-9]{64}")
                || files == null) {
            throw new IllegalArgumentException("Invalid snapshot manifest");
        }

        files = files.stream()
                .sorted(Comparator.comparing(SnapshotFileEntry::path))
                .toList();
    }
}
