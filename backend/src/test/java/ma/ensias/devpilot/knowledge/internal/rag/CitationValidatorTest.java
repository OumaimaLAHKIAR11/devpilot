package ma.ensias.devpilot.knowledge.internal.rag;

import ma.ensias.devpilot.knowledge.internal.retrieval.ContextPassage;
import ma.ensias.devpilot.knowledge.internal.retrieval.KnowledgeContext;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CitationValidatorTest {

    private final CitationValidator validator = new CitationValidator();
    private final KnowledgeContext context = context();

    @Test
    void resolvesKnownIdsDeduplicatedInTheirOriginalOrder() {
        List<ContextPassage> resolved = validator.validate(
                List.of("S2", "S1", "S2"),
                context
        );

        assertThat(resolved).extracting(ContextPassage::citationId)
                .containsExactly("S2", "S1");
        assertThat(resolved.getFirst().chunkId())
                .isEqualTo(context.passages().get(1).chunkId());
    }

    @Test
    void rejectsUnknownCitationIds() {
        assertThatThrownBy(() -> validator.validate(
                List.of("S999"),
                context
        )).isInstanceOf(InvalidCitationException.class);
    }

    @Test
    void rejectsUnresolvedMarkersInTheAnswer() {
        assertThatThrownBy(() -> validator.validateAnswerMarkers(
                "Unsupported [S3] claim",
                List.of("S1"),
                context
        )).isInstanceOf(InvalidCitationException.class);
    }

    @Test
    void requiresTextMarkersToMatchReturnedIds() {
        assertThatThrownBy(() -> validator.validateAnswerMarkers(
                "A documented fact [S1].",
                List.of("S1", "S2"),
                context
        )).isInstanceOf(InvalidCitationException.class);
    }

    private KnowledgeContext context() {
        return new KnowledgeContext(
                UUID.randomUUID(),
                "query",
                List.of(passage("S1"), passage("S2")),
                Instant.now(),
                "hybrid-rrf-v1"
        );
    }

    private ContextPassage passage(String id) {
        return new ContextPassage(
                id,
                UUID.randomUUID(),
                UUID.randomUUID(),
                "title",
                "https://example.test",
                "content",
                "JAVA",
                "en",
                0.1
        );
    }
}
