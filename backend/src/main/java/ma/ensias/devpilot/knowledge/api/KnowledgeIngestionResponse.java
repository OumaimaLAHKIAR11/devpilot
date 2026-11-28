package ma.ensias.devpilot.knowledge.api;

import java.util.UUID;

public record KnowledgeIngestionResponse(
        UUID jobId,
        UUID documentId,
        String status,
        String outcome
) {
}