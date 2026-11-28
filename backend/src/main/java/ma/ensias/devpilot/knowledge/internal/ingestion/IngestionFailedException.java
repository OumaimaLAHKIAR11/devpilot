package ma.ensias.devpilot.knowledge.internal.ingestion;

import java.util.UUID;

public class IngestionFailedException extends RuntimeException {

    private final UUID jobId;

    public IngestionFailedException(
            UUID jobId,
            String safeMessage,
            Throwable cause
    ) {
        super(safeMessage, cause);
        this.jobId = jobId;
    }

    public UUID jobId() {
        return jobId;
    }
}