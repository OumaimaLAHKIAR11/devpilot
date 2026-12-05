package ma.ensias.devpilot.knowledge.internal.retrieval;

import java.util.Objects;

public record RetrievalRequest(
        String query,
        int candidateLimit,
        int resultLimit,
        SearchFilters filters
) {
    public RetrievalRequest {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("query must not be blank");
        }
        if (candidateLimit < 1 || candidateLimit > 200) {
            throw new IllegalArgumentException(
                    "candidateLimit must be between 1 and 200"
            );
        }
        if (resultLimit < 1 || resultLimit > 50) {
            throw new IllegalArgumentException(
                    "resultLimit must be between 1 and 50"
            );
        }
        if (resultLimit > candidateLimit) {
            throw new IllegalArgumentException(
                    "resultLimit cannot exceed candidateLimit"
            );
        }
        filters = Objects.requireNonNullElseGet(
                filters,
                SearchFilters::defaults
        );
    }
}
