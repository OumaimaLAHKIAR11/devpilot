package ma.ensias.devpilot.buildtestserver.model;

import java.util.List;
import java.util.Objects;

/**
 * Public outcome of a build/test run.
 *
 * <p>{@code errorMessage} must be a stable, caller-safe message. Producers must
 * not place raw exception details, host paths, container identifiers,
 * credentials, or secrets in this result.</p>
 */
public record BuildTestResult(
        String runId,
        BuildTestStatus status,
        boolean patchApplied,
        List<CommandResult> commands,
        long totalDurationMs,
        String errorCode,
        String errorMessage
) {

    public BuildTestResult {
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("runId is required");
        }
        Objects.requireNonNull(status, "status is required");
        Objects.requireNonNull(commands, "commands is required");
        if (commands.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("commands must not contain null values");
        }
        if (totalDurationMs < 0) {
            throw new IllegalArgumentException(
                    "totalDurationMs must not be negative"
            );
        }
        if (errorCode != null && errorCode.isBlank()) {
            throw new IllegalArgumentException(
                    "errorCode must be null or non-blank"
            );
        }
        if (errorMessage != null && errorMessage.isBlank()) {
            throw new IllegalArgumentException(
                    "errorMessage must be null or non-blank"
            );
        }

        commands = List.copyOf(commands);
    }
}
