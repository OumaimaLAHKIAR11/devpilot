package ma.ensias.devpilot.knowledge.internal.indexing;

import java.util.UUID;

public record DocumentIndexingResult(
        UUID documentId,
        int chunkCount,
        boolean alreadyIndexed,
        UUID jobId
) {
}
