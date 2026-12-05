package ma.ensias.devpilot.knowledge.internal.retrieval;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CandidateFusionServiceTest {

    @Test
    void convertsLexicalHitsAndMergesThemWithVectorCandidates() {
        RetrievalCandidate vector = ReciprocalRankFusionTest.candidate(
                1, 0.95, null
        );
        LexicalSearchHit shared = hit(1, 0.75);
        LexicalSearchHit lexicalOnly = hit(2, 0.5);

        List<RetrievalCandidate> fused = new CandidateFusionService(
                new ReciprocalRankFusion(60)
        ).fuse(List.of(vector), List.of(shared, lexicalOnly));

        assertThat(fused).hasSize(2);
        assertThat(fused.getFirst().chunkId())
                .isEqualTo(ReciprocalRankFusionTest.id(1));
        assertThat(fused.getFirst().matchedBy())
                .containsExactlyInAnyOrder("VECTOR", "LEXICAL");
        assertThat(fused.getFirst().vectorScore()).isEqualTo(0.95);
        assertThat(fused.getFirst().lexicalScore()).isEqualTo(0.75);
        assertThat(fused.get(1).matchedBy()).containsExactly("LEXICAL");
        assertThat(fused.get(1).documentId()).isEqualTo(shared.documentId());
    }

    private LexicalSearchHit hit(int id, double score) {
        return new LexicalSearchHit(
                ReciprocalRankFusionTest.id(id),
                ReciprocalRankFusionTest.id(100),
                id,
                "content " + id,
                "title",
                "https://example.test/" + id,
                "JAVA",
                "en",
                score
        );
    }
}
