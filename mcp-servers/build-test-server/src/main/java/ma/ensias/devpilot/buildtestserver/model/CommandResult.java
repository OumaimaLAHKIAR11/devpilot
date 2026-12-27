package ma.ensias.devpilot.buildtestserver.model;

public record CommandResult(
        String operationId,
        int exitCode,
        long durationMs,
        String stdout,
        String stderr,
        boolean stdoutTruncated,
        boolean stderrTruncated
) {

    public CommandResult {
        if (operationId == null || operationId.isBlank()) {
            throw new IllegalArgumentException("operationId is required");
        }
        if (durationMs < 0) {
            throw new IllegalArgumentException("durationMs must not be negative");
        }
        if (stdout == null) {
            throw new IllegalArgumentException("stdout is required");
        }
        if (stderr == null) {
            throw new IllegalArgumentException("stderr is required");
        }
    }
}
