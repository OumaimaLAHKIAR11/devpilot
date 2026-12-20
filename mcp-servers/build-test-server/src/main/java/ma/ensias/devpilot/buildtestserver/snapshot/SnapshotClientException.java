package ma.ensias.devpilot.buildtestserver.snapshot;

public final class SnapshotClientException extends RuntimeException {

    public enum Code {
        CONFIGURATION,
        AUTHENTICATION_FAILED,
        REMOTE_ERROR,
        INVALID_RESPONSE,
        TOO_LARGE,
        TIMEOUT
    }

    private final Code code;

    public SnapshotClientException(Code code) {
        super(safeMessage(code));
        this.code = code;
    }

    public Code code() {
        return code;
    }

    private static String safeMessage(Code code) {
        return switch (code) {
            case CONFIGURATION -> "Snapshot client configuration is invalid";
            case AUTHENTICATION_FAILED -> "Git snapshot authentication failed";
            case REMOTE_ERROR -> "Git snapshot request failed";
            case INVALID_RESPONSE -> "Git snapshot response is invalid";
            case TOO_LARGE -> "Git snapshot response exceeds configured limits";
            case TIMEOUT -> "Git snapshot request timed out";
        };
    }
}
