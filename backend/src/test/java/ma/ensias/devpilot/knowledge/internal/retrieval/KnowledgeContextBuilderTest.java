package ma.ensias.devpilot.knowledge.internal.retrieval;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KnowledgeContextBuilderTest {

    @Test
    void createsCitationIdsDeduplicatesAndUsesRerankScore() {
        RetrievalCandidate first = candidate(1, "first", 0.2, 0.8);
        RetrievalCandidate duplicate = candidate(1, "duplicate", 0.3, null);
        RetrievalCandidate second = candidate(2, "second", 0.4, null);

        KnowledgeContext context = new KnowledgeContextBuilder(1000)
                .build("question", List.of(first, duplicate, second));

        assertThat(context.contextId()).isNotNull();
        assertThat(context.retrievalVersion()).isEqualTo("hybrid-rrf-v1");
        assertThat(context.passages()).hasSize(2);
        assertThat(context.passages()).extracting(ContextPassage::citationId)
                .containsExactly("S1", "S2");
        assertThat(context.passages().getFirst().chunkId())
                .isEqualTo(first.chunkId());
        assertThat(context.passages().getFirst().relevanceScore())
                .isEqualTo(0.8);
        assertThat(context.passages().get(1).relevanceScore())
                .isEqualTo(0.4);
        assertThatThrownBy(() -> context.passages().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsWholePassageRatherThanTruncatingWhenBudgetIsExceeded() {
        assertThatThrownBy(() -> new KnowledgeContextBuilder(20)
                .build("q", List.of(candidate(1, "a passage that is too long", 0.2, null))))
                .isInstanceOf(ContextBudgetExceededException.class);
    }

    @Test
    void rejectsInvalidBudget() {
        assertThatThrownBy(() -> new KnowledgeContextBuilder(0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private RetrievalCandidate candidate(
            int id,
            String content,
            double fusedScore,
            Double rerankScore
    ) {
        return new RetrievalCandidate(
                ReciprocalRankFusionTest.id(id),
                ReciprocalRankFusionTest.id(100),
                id,
                content,
                "title",
                "https://example.test",
                "JAVA",
                "en",
                null,
                null,
                null,
                null,
                fusedScore,
                rerankScore,
                java.util.Set.of("VECTOR")
        );
    }
}
