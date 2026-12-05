package ma.ensias.devpilot.knowledge.internal.rag.evaluation;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public record RetrievalEvaluationCase(
        List<UUID> rankedChunkIds,
        Set<UUID> relevantChunkIds
) {
    public RetrievalEvaluationCase {
        rankedChunkIds = List.copyOf(
                Objects.requireNonNull(rankedChunkIds)
        );
        relevantChunkIds = Set.copyOf(
                Objects.requireNonNull(relevantChunkIds)
        );
    }
}
