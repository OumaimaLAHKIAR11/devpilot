package ma.ensias.devpilot.knowledge.internal.retrieval;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RrfCandidateRerankerTest {

    @Test
    void preservesOrderAndCopiesFusedScoreAsRerankScore() {
        RetrievalCandidate first = candidate(1, 0.04);
        RetrievalCandidate second = candidate(2, 0.02);

        List<RetrievalCandidate> reranked =
                new RrfCandidateReranker().rerank(List.of(first, second));

        assertThat(reranked).extracting(RetrievalCandidate::chunkId)
                .containsExactly(first.chunkId(), second.chunkId());
        assertThat(reranked)
                .extracting(RetrievalCandidate::rerankScore)
                .containsExactly(0.04, 0.02);
    }

    private RetrievalCandidate candidate(int id, double score) {
        return new RetrievalCandidate(
                ReciprocalRankFusionTest.id(id),
                ReciprocalRankFusionTest.id(100),
                id,
                "content",
                "title",
                null,
                "JAVA",
                "en",
                0.5,
                null,
                1,
                null,
                score,
                null,
                java.util.Set.of("VECTOR")
        );
    }
}
