package ma.ensias.devpilot.knowledge.internal.rag;

import ma.ensias.devpilot.knowledge.internal.retrieval.ContextPassage;
import ma.ensias.devpilot.knowledge.internal.retrieval.HybridRetrievalService;
import ma.ensias.devpilot.knowledge.internal.retrieval.KnowledgeContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RagAnswerServiceTest {

    private final HybridRetrievalService retrieval =
            mock(HybridRetrievalService.class);
    private final RagPromptBuilder promptBuilder =
            mock(RagPromptBuilder.class);
    private final GroundedAnswerGenerator generator =
            mock(GroundedAnswerGenerator.class);
    private final CitationValidator citationValidator =
            new CitationValidator();
    private final KnowledgeContext context = context("S1");
    private final GroundedPrompt prompt =
            new GroundedPrompt("system", "user", "prompt-v1");
    private final RagAnswerService service = new RagAnswerService(
            retrieval, promptBuilder, generator, citationValidator, 20, 5
    );

    @BeforeEach
    void configure() {
        when(generator.modelId()).thenReturn("configured-chat-model");
        when(retrieval.retrieve(any())).thenReturn(context);
        when(promptBuilder.build(any(), any())).thenReturn(prompt);
    }

    @Test
    void returnsGroundedAnswerWithBackendResolvedCitation() {
        when(generator.generate(prompt)).thenReturn(new GeneratedAnswer(
                "The documented behavior is to fail fast [S1].",
                List.of("S1"),
                false
        ));

        RagAnswer answer = service.answer(
                new RagQuestion("What is documented?", "JAVA", "en")
        );

        assertThat(answer.abstained()).isFalse();
        assertThat(answer.answer()).contains("[S1]");
        assertThat(answer.model()).isEqualTo("configured-chat-model");
        assertThat(answer.promptVersion()).isEqualTo("prompt-v1");
        assertThat(answer.citations()).hasSize(1);
        assertThat(answer.citations().getFirst().chunkId())
                .isEqualTo(context.passages().getFirst().chunkId());
    }

    @Test
    void abstainsWithoutRetrievingEvidenceAndNeverCallsGenerator() {
        when(retrieval.retrieve(any())).thenReturn(context());

        RagAnswer answer = service.answer(
                new RagQuestion("No evidence?", null, null)
        );

        assertThat(answer.abstained()).isTrue();
        assertThat(answer.citations()).isEmpty();
        assertThat(answer.abstentionReason()).isNotBlank();
        verify(generator, never()).generate(any());
    }

    @Test
    void abstainsWhenGeneratorReportsInsufficientEvidence() {
        when(generator.generate(prompt)).thenReturn(
                new GeneratedAnswer("", List.of(), true)
        );

        RagAnswer answer = service.answer(
                new RagQuestion("Unanswerable?", null, null)
        );

        assertThat(answer.abstained()).isTrue();
        assertThat(answer.citations()).isEmpty();
    }

    @Test
    void abstainsWhenGeneratorReturnsMalformedOutput() {
        when(generator.generate(prompt)).thenThrow(
                new InvalidGeneratedAnswerException(
                        new IllegalArgumentException("invalid JSON")
                )
        );

        RagAnswer answer = service.answer(
                new RagQuestion("Question?", null, null)
        );

        assertThat(answer.abstained()).isTrue();
        assertThat(answer.answer()).isEmpty();
        assertThat(answer.citations()).isEmpty();
    }

    @Test
    void abstainsWhenGeneratorInventsCitationOrReturnsInvalidOutput() {
        when(generator.generate(prompt)).thenReturn(new GeneratedAnswer(
                "Unsupported claim [S99].",
                List.of("S99"),
                false
        ));

        RagAnswer answer = service.answer(
                new RagQuestion("Question?", null, null)
        );

        assertThat(answer.abstained()).isTrue();
        assertThat(answer.citations()).isEmpty();
        assertThat(answer.answer()).isEmpty();
    }

    @Test
    void providerErrorsKeepTheirCauseBehindAControlledException() {
        RuntimeException cause = new IllegalStateException("private provider detail");
        when(generator.generate(prompt)).thenThrow(cause);

        assertThatThrownBy(() -> service.answer(
                new RagQuestion("Question?", null, null)
        ))
                .isInstanceOf(RagGenerationException.class)
                .hasCause(cause)
                .hasMessage("Answer generation is temporarily unavailable");
    }

    private KnowledgeContext context(String citationId) {
        return new KnowledgeContext(
                UUID.randomUUID(),
                "query",
                List.of(new ContextPassage(
                        citationId,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "Guide",
                        "https://example.test/guide",
                        "The service fails fast.",
                        "JAVA",
                        "en",
                        0.1
                )),
                Instant.now(),
                "hybrid-rrf-v1"
        );
    }

    private KnowledgeContext context() {
        return new KnowledgeContext(
                UUID.randomUUID(),
                "query",
                List.of(),
                Instant.now(),
                "hybrid-rrf-v1"
        );
    }
}
