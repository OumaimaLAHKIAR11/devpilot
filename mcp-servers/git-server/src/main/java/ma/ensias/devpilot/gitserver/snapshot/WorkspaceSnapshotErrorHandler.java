package ma.ensias.devpilot.gitserver.snapshot;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = WorkspaceSnapshotController.class)
public class WorkspaceSnapshotErrorHandler {

    @ExceptionHandler(SnapshotExportException.class)
    public ResponseEntity<SnapshotErrorResponse> handleSnapshotException(
            SnapshotExportException exception
    ) {
        SnapshotErrorCode code = exception.errorCode();
        return ResponseEntity.status(code.httpStatus())
                .contentType(MediaType.APPLICATION_JSON)
                .body(new SnapshotErrorResponse(
                        code.name(),
                        publicMessage(code)
                ));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<SnapshotErrorResponse> handleInvalidBody() {
        return ResponseEntity.badRequest()
                .body(new SnapshotErrorResponse(
                        SnapshotErrorCode.INVALID_REQUEST.name(),
                        "Invalid snapshot request"
                ));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<SnapshotErrorResponse> handleInvalidRequest() {
        return ResponseEntity.badRequest()
                .body(new SnapshotErrorResponse(
                        SnapshotErrorCode.INVALID_REQUEST.name(),
                        "Invalid snapshot request"
                ));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<SnapshotErrorResponse> handleUnexpectedFailure(
            Exception ignored
    ) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new SnapshotErrorResponse(
                        SnapshotErrorCode.EXPORT_FAILED.name(),
                        "Snapshot export failed"
                ));
    }

    private static String publicMessage(SnapshotErrorCode code) {
        return switch (code) {
            case INVALID_REQUEST -> "Invalid snapshot request";
            case WORKSPACE_NOT_FOUND -> "Workspace not found";
            case REPOSITORY_NOT_FOUND -> "Repository not found";
            case COMMIT_NOT_FOUND -> "Commit not found";
            case UNSUPPORTED_ENTRY -> "Commit contains an unsupported file entry";
            case SNAPSHOT_LIMIT_EXCEEDED -> "Snapshot exceeds configured limits";
            case EXPORT_BUSY -> "Snapshot export capacity is unavailable";
            case EXPORT_FAILED -> "Snapshot export failed";
        };
    }
}
