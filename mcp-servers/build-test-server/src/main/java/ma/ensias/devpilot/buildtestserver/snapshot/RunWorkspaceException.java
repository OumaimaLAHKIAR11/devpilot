package ma.ensias.devpilot.buildtestserver.snapshot;

import java.io.IOException;

public final class RunWorkspaceException extends IOException {

    public enum Code {
        INVALID_CONFIGURATION,
        INVALID_SNAPSHOT,
        INVALID_PATH,
        LIMIT_EXCEEDED,
        CAPACITY_EXCEEDED,
        EXTRACTION_FAILED,
        PUBLICATION_FAILED,
        CLEANUP_FAILED,
        OPERATION_IN_PROGRESS,
        WORKSPACE_CLOSING,
        CLOSE_WAIT_TIMED_OUT,
        OPERATION_INTERRUPTED
    }

    private final Code code;

    public RunWorkspaceException(Code code) {
        super(safeMessage(code));
        this.code = code;
    }

    public RunWorkspaceException(Code code, Throwable cause) {
        super(safeMessage(code), cause);
        this.code = code;
    }

    public Code code() {
        return code;
    }

    private static String safeMessage(Code code) {
        return switch (code) {
            case INVALID_CONFIGURATION -> "Run workspace configuration is invalid";
            case INVALID_SNAPSHOT -> "Validated snapshot is invalid";
            case INVALID_PATH -> "Snapshot contains a path that cannot be materialized safely";
            case LIMIT_EXCEEDED -> "Snapshot exceeds run workspace limits";
            case CAPACITY_EXCEEDED -> "Run workspace materialization capacity is exhausted";
            case EXTRACTION_FAILED -> "Snapshot could not be materialized";
            case PUBLICATION_FAILED -> "Run workspace could not be published atomically";
            case CLEANUP_FAILED -> "Run workspace cleanup failed";
            case OPERATION_IN_PROGRESS -> "A run workspace operation is already in progress";
            case WORKSPACE_CLOSING -> "Run workspace is closing or unavailable";
            case CLOSE_WAIT_TIMED_OUT -> "Timed out waiting for run workspace operations";
            case OPERATION_INTERRUPTED -> "Interrupted while waiting for run workspace operations";
        };
    }
}
