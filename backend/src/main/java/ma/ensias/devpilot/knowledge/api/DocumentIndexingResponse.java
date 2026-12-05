package ma.ensias.devpilot.knowledge.api;

import java.util.UUID;

public record DocumentIndexingResponse(
        UUID documentId,
        String status,
        int chunkCount,
        boolean alreadyIndexed,
        UUID jobId
) {
}
