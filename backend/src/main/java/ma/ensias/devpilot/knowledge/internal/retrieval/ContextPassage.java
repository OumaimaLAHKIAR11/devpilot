package ma.ensias.devpilot.knowledge.internal.retrieval;

import java.util.Objects;
import java.util.UUID;

public record ContextPassage(
        String citationId,
        UUID chunkId,
        UUID documentId,
        String title,
        String sourceUri,
        String content,
        String technology,
        String language,
        double relevanceScore
) {
    public ContextPassage {
        if (citationId == null || citationId.isBlank()) {
            throw new IllegalArgumentException("citationId is required");
        }
        Objects.requireNonNull(chunkId, "chunkId is required");
        Objects.requireNonNull(documentId, "documentId is required");
        Objects.requireNonNull(content, "content is required");
        if (!Double.isFinite(relevanceScore)) {
            throw new IllegalArgumentException(
                    "relevanceScore must be finite"
            );
        }
    }
}
