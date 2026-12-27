package ma.ensias.devpilot.buildtestserver.model;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Request contract for a predefined build/test operation.
 * The unified diff is limited to 1 MiB when encoded as UTF-8.
 */
public record BuildTestRequest(
        String workspaceId,
        String unifiedDiff,
        BuildProfile buildProfile
) {

    public static final int MAX_UNIFIED_DIFF_BYTES = 1_048_576;

    private static final Pattern VALID_WORKSPACE_ID =
            Pattern.compile("[a-zA-Z0-9_-]{1,64}");

    public BuildTestRequest {
        if (workspaceId == null || workspaceId.isBlank()) {
            throw new IllegalArgumentException("workspaceId is required");
        }
        if (!VALID_WORKSPACE_ID.matcher(workspaceId).matches()) {
            throw new IllegalArgumentException("workspaceId has an invalid format");
        }
        if (unifiedDiff == null || unifiedDiff.isBlank()) {
            throw new IllegalArgumentException("unifiedDiff is required");
        }
        if (unifiedDiff.length() > MAX_UNIFIED_DIFF_BYTES) {
            throw new IllegalArgumentException("unifiedDiff exceeds the maximum size");
        }
        if (unifiedDiff.getBytes(StandardCharsets.UTF_8).length
                > MAX_UNIFIED_DIFF_BYTES) {
            throw new IllegalArgumentException("unifiedDiff exceeds the maximum size");
        }
        Objects.requireNonNull(buildProfile, "buildProfile is required");
    }
}
