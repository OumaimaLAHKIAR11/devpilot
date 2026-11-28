package ma.ensias.devpilot.knowledge.internal.persistence;

import java.util.UUID;

public record ChunkSearchHit(
        UUID documentId,
        UUID chunkId,
        int chunkIndex,
        String content,
        String title,
        String sourceUri,
        String technology,
        String language,
        double similarity
) {
}
