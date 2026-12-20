package ma.ensias.devpilot.buildtestserver.snapshot;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

public record SnapshotManifest(String commitSha, List<SnapshotFileEntry> files) {

    public SnapshotManifest {
        if (commitSha == null
                || !commitSha.matches("[a-f0-9]{40}|[a-f0-9]{64}")
                || files == null) {
            throw new IllegalArgumentException("Invalid snapshot manifest");
        }
        files = files.stream()
                .map(Objects::requireNonNull)
                .sorted(Comparator.comparing(SnapshotFileEntry::path))
                .toList();
    }
}
