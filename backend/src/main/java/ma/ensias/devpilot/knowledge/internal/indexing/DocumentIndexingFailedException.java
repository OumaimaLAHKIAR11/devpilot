package ma.ensias.devpilot.knowledge.internal.indexing;

import java.util.UUID;

public class DocumentIndexingFailedException extends RuntimeException {

    private final UUID documentId;
    private final UUID jobId;

    public DocumentIndexingFailedException(
            UUID documentId,
            UUID jobId,
            Throwable cause
    ) {
        super("Document indexing failed", cause);
        this.documentId = documentId;
        this.jobId = jobId;
    }

    public UUID documentId() {
        return documentId;
    }

    public UUID jobId() {
        return jobId;
    }
}
