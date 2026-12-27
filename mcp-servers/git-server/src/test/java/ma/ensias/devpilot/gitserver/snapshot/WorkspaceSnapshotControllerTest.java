package ma.ensias.devpilot.gitserver.snapshot;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class WorkspaceSnapshotControllerTest {

    @Test
    void mapsInternalFailuresWithoutExposingExceptionDetails() {
        WorkspaceSnapshotErrorHandler handler =
                new WorkspaceSnapshotErrorHandler();

        ResponseEntity<SnapshotErrorResponse> response =
                handler.handleSnapshotException(new SnapshotExportException(
                        SnapshotErrorCode.EXPORT_FAILED,
                        new IOException("C:\\private\\workspace\\secret")
                ));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("EXPORT_FAILED", response.getBody().errorCode());
        assertEquals("Snapshot export failed", response.getBody().message());
        assertFalse(response.getBody().message().contains("private"));
    }
}
