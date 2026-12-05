package ma.ensias.devpilot.knowledge.internal.retrieval;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record KnowledgeContext(
        UUID contextId,
        String query,
        List<ContextPassage> passages,
        Instant createdAt,
        String retrievalVersion
) {
    public KnowledgeContext {
        Objects.requireNonNull(contextId, "contextId is required");
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("query is required");
        }
        passages = List.copyOf(
                Objects.requireNonNull(passages, "passages are required")
        );
        Objects.requireNonNull(createdAt, "createdAt is required");
        if (retrievalVersion == null || retrievalVersion.isBlank()) {
            throw new IllegalArgumentException("retrievalVersion is required");
        }
    }
}
