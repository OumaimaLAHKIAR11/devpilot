package ma.ensias.devpilot.knowledge.internal.rag;

import ma.ensias.devpilot.knowledge.api.AnswerCitation;
import ma.ensias.devpilot.knowledge.internal.retrieval.HybridRetrievalService;
import ma.ensias.devpilot.knowledge.internal.retrieval.KnowledgeContext;
import ma.ensias.devpilot.knowledge.internal.retrieval.SearchFilters;
import ma.ensias.devpilot.knowledge.internal.retrieval.RetrievalRequest;
import ma.ensias.devpilot.knowledge.internal.retrieval.ContextPassage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class RagAnswerService {

    private static final Logger LOGGER =
            LoggerFactory.getLogger(RagAnswerService.class);
    private static final int MAX_ANSWER_CHARACTERS = 12_000;
    private static final String NO_EVIDENCE =
            "No relevant knowledge passages were found.";
    private static final String INSUFFICIENT_EVIDENCE =
            "The available sources do not provide enough evidence.";
    private static final String INVALID_GENERATION =
            "A grounded answer could not be produced from the available sources.";

    private final HybridRetrievalService retrieval;
    private final RagPromptBuilder promptBuilder;
    private final GroundedAnswerGenerator generator;
    private final CitationValidator citationValidator;
    private final int candidateLimit;
    private final int resultLimit;

    public RagAnswerService(
            HybridRetrievalService retrieval,
            RagPromptBuilder promptBuilder,
            GroundedAnswerGenerator generator,
            CitationValidator citationValidator,
            @Value("${devpilot.knowledge.rag.candidate-limit:40}")
            int candidateLimit,
            @Value("${devpilot.knowledge.rag.result-limit:8}")
            int resultLimit
    ) {
        this.retrieval = Objects.requireNonNull(retrieval);
        this.promptBuilder = Objects.requireNonNull(promptBuilder);
        this.generator = Objects.requireNonNull(generator);
        this.citationValidator = Objects.requireNonNull(citationValidator);
        this.candidateLimit = candidateLimit;
        this.resultLimit = resultLimit;
    }

    public RagAnswer answer(RagQuestion question) {
        Objects.requireNonNull(question, "question is required");

        UUID answerId = UUID.randomUUID();
        SearchFilters filters = new SearchFilters(
                question.technology() == null
                        ? List.of()
                        : List.of(question.technology()),
                question.language() == null
                        ? List.of()
                        : List.of(question.language()),
                true,
                true
        );
        KnowledgeContext context = retrieval.retrieve(new RetrievalRequest(
                question.question(),
                candidateLimit,
                resultLimit,
                filters
        ));

        if (context.passages().isEmpty()) {
            return abstain(answerId, context, NO_EVIDENCE);
        }

        GroundedPrompt prompt;
        try {
            prompt = promptBuilder.build(question, context);
        } catch (PromptBudgetExceededException exception) {
            return abstain(answerId, context, INSUFFICIENT_EVIDENCE);
        }

        GeneratedAnswer generated;
        long generationStarted = System.nanoTime();
        try {
            generated = generator.generate(prompt);
        } catch (InvalidGeneratedAnswerException exception) {
            return abstain(answerId, context, INVALID_GENERATION);
        } catch (RuntimeException exception) {
            LOGGER.warn(
                    "RAG generation failed answerId={} causeType={}",
                    answerId,
                    exception.getClass().getSimpleName()
            );
            throw new RagGenerationException(answerId, exception);
        } finally {
            LOGGER.debug(
                    "RAG generation completed answerId={} model={} durationMs={}",
                    answerId,
                    safeModelId(),
                    (System.nanoTime() - generationStarted) / 1_000_000
            );
        }

        if (generated == null
                || generated.insufficientEvidence()
                || generated.answerText() == null
                || generated.answerText().isBlank()
                || generated.answerText().length() > MAX_ANSWER_CHARACTERS) {
            return abstain(answerId, context, INSUFFICIENT_EVIDENCE);
        }

        String answerText = generated.answerText().strip();
        List<ContextPassage> resolvedPassages;
        try {
            resolvedPassages = citationValidator.validate(
                    generated.citedSourceIds(),
                    context
            );
            citationValidator.validateAnswerMarkers(
                    answerText,
                    generated.citedSourceIds(),
                    context
            );
        } catch (InvalidCitationException exception) {
            return abstain(answerId, context, INVALID_GENERATION);
        }

        if (resolvedPassages.isEmpty()) {
            return abstain(answerId, context, INSUFFICIENT_EVIDENCE);
        }

        List<AnswerCitation> citations = resolvedPassages.stream()
                .map(passage -> new AnswerCitation(
                        passage.citationId(),
                        passage.chunkId(),
                        passage.documentId(),
                        passage.title(),
                        passage.sourceUri(),
                        passage.technology(),
                        passage.language()
                ))
                .toList();

        LOGGER.info(
                "RAG answer completed answerId={} contextId={} model={} "
                        + "passages={} citations={} abstained=false",
                answerId,
                context.contextId(),
                safeModelId(),
                context.passages().size(),
                citations.size()
        );
        return new RagAnswer(
                answerId,
                context.contextId(),
                answerText,
                citations,
                false,
                null,
                safeModelId(),
                prompt.promptVersion()
        );
    }

    private RagAnswer abstain(
            UUID answerId,
            KnowledgeContext context,
            String reason
    ) {
        LOGGER.info(
                "RAG answer abstained answerId={} contextId={} model={} "
                        + "passages={} reason={}",
                answerId,
                context.contextId(),
                safeModelId(),
                context.passages().size(),
                reason
        );
        return new RagAnswer(
                answerId,
                context.contextId(),
                "",
                List.of(),
                true,
                reason,
                safeModelId(),
                RagPromptBuilder.PROMPT_VERSION
        );
    }

    private String safeModelId() {
        String modelId = generator.modelId();
        return modelId == null || modelId.isBlank()
                ? "unconfigured"
                : modelId;
    }
}
