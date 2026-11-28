
package ma.ensias.devpilot.knowledge.internal.chunking;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public record KnowledgeChunk(
        UUID id,
        UUID documentId,
        int chunkIndex,
        String content,
        int startOffset,
        int endOffset,
        Map<String, String> metadata
) {
    public KnowledgeChunk {
        Objects.requireNonNull(id, "Chunk id is required");
        Objects.requireNonNull(
                documentId,
                "Document id is required"
        );

        if (chunkIndex < 0) {
            throw new IllegalArgumentException(
                    "chunkIndex must be >= 0"
            );
        }

        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException(
                    "content is required"
            );
        }

        if (startOffset < 0 || endOffset <= startOffset) {
            throw new IllegalArgumentException(
                    "Invalid offsets"
            );
        }

        if (endOffset - startOffset != content.length()) {
            throw new IllegalArgumentException(
                    "Offsets must match content length"
            );
        }

        metadata = metadata == null
                ? Map.of()
                : Map.copyOf(metadata);
    }
}
