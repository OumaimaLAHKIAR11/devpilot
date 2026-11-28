package ma.ensias.devpilot.knowledge.internal.ingestion;

import java.util.UUID;

import ma.ensias.devpilot.knowledge.internal.application.DocumentImportOutcome;
import ma.ensias.devpilot.knowledge.internal.domain.IngestionJobStatus;

public record IngestionResult(
        UUID jobId,
        UUID documentId,
        IngestionJobStatus status,
        DocumentImportOutcome outcome
) {
}