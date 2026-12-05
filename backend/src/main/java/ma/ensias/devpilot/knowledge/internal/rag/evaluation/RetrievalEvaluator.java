package ma.ensias.devpilot.knowledge.internal.rag.evaluation;

import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Component
public class RetrievalEvaluator {

    public RetrievalMetrics evaluate(
            List<UUID> rankedChunkIds,
            Set<UUID> relevantChunkIds,
            int k
    ) {
        Objects.requireNonNull(rankedChunkIds);
        Objects.requireNonNull(relevantChunkIds);
        if (k < 1) {
            throw new IllegalArgumentException("k must be positive");
        }

        int relevantInTopK = 0;
        double reciprocalRank = 0;
        Set<UUID> seenRelevant = new HashSet<>();
        int limit = Math.min(k, rankedChunkIds.size());
        for (int index = 0; index < limit; index++) {
            UUID chunkId = Objects.requireNonNull(rankedChunkIds.get(index));
            if (relevantChunkIds.contains(chunkId)
                    && seenRelevant.add(chunkId)) {
                relevantInTopK++;
                if (reciprocalRank == 0) {
                    reciprocalRank = 1.0 / (index + 1);
                }
            }
        }

        double precision = (double) relevantInTopK / k;
        double recall = relevantChunkIds.isEmpty()
                ? 0
                : (double) relevantInTopK / relevantChunkIds.size();
        return new RetrievalMetrics(precision, recall, reciprocalRank);
    }

    public RetrievalMetrics evaluateAll(
            List<RetrievalEvaluationCase> cases,
            int k
    ) {
        Objects.requireNonNull(cases);
        if (cases.isEmpty()) {
            throw new IllegalArgumentException(
                    "At least one retrieval evaluation case is required"
            );
        }

        double precisionTotal = 0;
        double recallTotal = 0;
        double reciprocalRankTotal = 0;
        for (RetrievalEvaluationCase evaluationCase : cases) {
            RetrievalMetrics metrics = evaluate(
                    evaluationCase.rankedChunkIds(),
                    evaluationCase.relevantChunkIds(),
                    k
            );
            precisionTotal += metrics.precisionAtK();
            recallTotal += metrics.recallAtK();
            reciprocalRankTotal += metrics.meanReciprocalRank();
        }
        return new RetrievalMetrics(
                precisionTotal / cases.size(),
                recallTotal / cases.size(),
                reciprocalRankTotal / cases.size()
        );
    }
}
