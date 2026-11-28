package ma.ensias.devpilot.knowledge.internal.retrieval;

import ma.ensias.devpilot.knowledge.internal.persistence.ChunkSearchHit;

import java.util.List;

public record KnowledgeSearchResult(
        List<ChunkSearchHit> results
) {
    public KnowledgeSearchResult {
        results = results == null ? List.of() : List.copyOf(results);
    }
}
