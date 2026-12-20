package ma.ensias.devpilot.gitserver.snapshot;

import java.util.regex.Pattern;

public record SnapshotRequest(
        String workspaceId,
        String commitSha
) {
    private static final Pattern VALID_WORKSPACE_ID =
            Pattern.compile("[a-zA-Z0-9_-]{1,64}");
    private static final Pattern FULL_COMMIT_SHA =
            Pattern.compile("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}");

    public SnapshotRequest {
        if (workspaceId == null
                || !VALID_WORKSPACE_ID.matcher(workspaceId).matches()
                || commitSha == null
                || !FULL_COMMIT_SHA.matcher(commitSha).matches()) {
            throw new IllegalArgumentException("Invalid snapshot request");
        }
    }
}
