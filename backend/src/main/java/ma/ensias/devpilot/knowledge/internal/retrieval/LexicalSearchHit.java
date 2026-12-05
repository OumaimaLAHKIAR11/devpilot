package ma.ensias.devpilot.knowledge.internal.retrieval;

import java.util.Objects;
import java.util.UUID;

public record LexicalSearchHit(
        UUID chunkId,
        UUID documentId,
        int chunkIndex,
        String content,
        String title,
        String sourceUri,
        String technology,
        String language,
        double score
) {
    public LexicalSearchHit {
        Objects.requireNonNull(chunkId, "chunkId is required");
        Objects.requireNonNull(documentId, "documentId is required");
        Objects.requireNonNull(content, "content is required");
        if (chunkIndex < 0 || !Double.isFinite(score) || score < 0) {
            throw new IllegalArgumentException("Invalid lexical hit");
        }
    }
}
