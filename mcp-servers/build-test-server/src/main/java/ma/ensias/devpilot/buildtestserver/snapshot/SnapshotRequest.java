package ma.ensias.devpilot.buildtestserver.snapshot;

public record SnapshotRequest(String workspaceId, String commitSha) {
}
