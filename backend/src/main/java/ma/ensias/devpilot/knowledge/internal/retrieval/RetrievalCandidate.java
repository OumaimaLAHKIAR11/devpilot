package ma.ensias.devpilot.knowledge.internal.retrieval;

import ma.ensias.devpilot.knowledge.internal.persistence.ChunkSearchHit;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public record RetrievalCandidate(
        UUID chunkId,
        UUID documentId,
        int chunkIndex,
        String content,
        String title,
        String sourceUri,
        String technology,
        String language,
        Double vectorScore,
        Double lexicalScore,
        Integer vectorRank,
        Integer lexicalRank,
        double fusedScore,
        Double rerankScore,
        Set<String> matchedBy
) {
    public RetrievalCandidate {
        Objects.requireNonNull(chunkId, "chunkId is required");
        Objects.requireNonNull(documentId, "documentId is required");
        Objects.requireNonNull(content, "content is required");
        if (chunkIndex < 0 || !Double.isFinite(fusedScore) || fusedScore < 0) {
            throw new IllegalArgumentException("Invalid candidate scores or index");
        }
        validateOptionalScore(vectorScore);
        validateOptionalScore(lexicalScore);
        validateOptionalScore(rerankScore);
        validateRank(vectorRank);
        validateRank(lexicalRank);
        matchedBy = Set.copyOf(
                new LinkedHashSet<>(
                        Objects.requireNonNull(matchedBy, "matchedBy is required")
                )
        );
    }

    public static RetrievalCandidate fromVector(ChunkSearchHit hit) {
        return new RetrievalCandidate(
                hit.chunkId(),
                hit.documentId(),
                hit.chunkIndex(),
                hit.content(),
                hit.title(),
                hit.sourceUri(),
                hit.technology(),
                hit.language(),
                hit.similarity(),
                null,
                null,
                null,
                0,
                null,
                Set.of("VECTOR")
        );
    }

    public RetrievalCandidate withFusion(
            Double vectorScore,
            Double lexicalScore,
            Integer vectorRank,
            Integer lexicalRank,
            double fusedScore,
            Set<String> matchedBy
    ) {
        return new RetrievalCandidate(
                chunkId, documentId, chunkIndex, content, title, sourceUri,
                technology, language, vectorScore, lexicalScore, vectorRank,
                lexicalRank, fusedScore, rerankScore, matchedBy
        );
    }

    public RetrievalCandidate withRerankScore(Double score) {
        return new RetrievalCandidate(
                chunkId, documentId, chunkIndex, content, title, sourceUri,
                technology, language, vectorScore, lexicalScore, vectorRank,
                lexicalRank, fusedScore, score, matchedBy
        );
    }

    private static void validateOptionalScore(Double score) {
        if (score != null && !Double.isFinite(score)) {
            throw new IllegalArgumentException("Scores must be finite");
        }
    }

    private static void validateRank(Integer rank) {
        if (rank != null && rank < 1) {
            throw new IllegalArgumentException("Ranks must be positive");
        }
    }
}
