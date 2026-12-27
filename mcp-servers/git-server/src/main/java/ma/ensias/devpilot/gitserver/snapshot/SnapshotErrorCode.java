package ma.ensias.devpilot.gitserver.snapshot;

import org.springframework.http.HttpStatus;

public enum SnapshotErrorCode {
    INVALID_REQUEST(HttpStatus.BAD_REQUEST),
    WORKSPACE_NOT_FOUND(HttpStatus.NOT_FOUND),
    REPOSITORY_NOT_FOUND(HttpStatus.NOT_FOUND),
    COMMIT_NOT_FOUND(HttpStatus.NOT_FOUND),
    UNSUPPORTED_ENTRY(HttpStatus.UNPROCESSABLE_ENTITY),
    SNAPSHOT_LIMIT_EXCEEDED(HttpStatus.PAYLOAD_TOO_LARGE),
    EXPORT_BUSY(HttpStatus.SERVICE_UNAVAILABLE),
    EXPORT_FAILED(HttpStatus.INTERNAL_SERVER_ERROR);

    private final HttpStatus httpStatus;

    SnapshotErrorCode(HttpStatus httpStatus) {
        this.httpStatus = httpStatus;
    }

    public HttpStatus httpStatus() {
        return httpStatus;
    }
}
