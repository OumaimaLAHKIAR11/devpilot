package ma.ensias.devpilot.knowledge.api;

import java.util.Objects;
import java.util.UUID;

public record AnswerCitation(
        String citationId,
        UUID chunkId,
        UUID documentId,
        String title,
        String sourceUri,
        String technology,
        String language
) {
    public AnswerCitation {
        if (citationId == null || citationId.isBlank()) {
            throw new IllegalArgumentException("citationId is required");
        }
        Objects.requireNonNull(chunkId, "chunkId is required");
        Objects.requireNonNull(documentId, "documentId is required");
    }
}
