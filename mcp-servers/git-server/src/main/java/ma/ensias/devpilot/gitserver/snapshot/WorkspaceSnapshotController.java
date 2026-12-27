package ma.ensias.devpilot.gitserver.snapshot;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequestMapping("/internal/workspace-snapshots")
public class WorkspaceSnapshotController {

    private final SnapshotExporter exporter;

    public WorkspaceSnapshotController(SnapshotExporter exporter) {
        this.exporter = exporter;
    }

    @PostMapping
    public ResponseEntity<StreamingResponseBody> export(
            @RequestBody SnapshotRequest request
    ) {
        PreparedSnapshot snapshot = exporter.prepare(
                request.workspaceId(),
                request.commitSha()
        );
        StreamingResponseBody body = output -> {
            try (snapshot) {
                snapshot.writeMultipart(output);
            }
        };

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(
                        "multipart/mixed; boundary=" + snapshot.boundary()
                ))
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .contentLength(snapshot.contentLength())
                .body(body);
    }
}
