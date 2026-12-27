package ma.ensias.devpilot.gitserver.snapshot;

public record SnapshotErrorResponse(
        String errorCode,
        String message
) {
}
