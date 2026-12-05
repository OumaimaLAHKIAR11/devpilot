package ma.ensias.devpilot.knowledge.internal.rag.evaluation;

public record RetrievalMetrics(
        double precisionAtK,
        double recallAtK,
        double meanReciprocalRank
) {
    public RetrievalMetrics {
        if (!Double.isFinite(precisionAtK)
                || !Double.isFinite(recallAtK)
                || !Double.isFinite(meanReciprocalRank)
                || precisionAtK < 0
                || recallAtK < 0
                || meanReciprocalRank < 0) {
            throw new IllegalArgumentException("Invalid retrieval metrics");
        }
    }
}
