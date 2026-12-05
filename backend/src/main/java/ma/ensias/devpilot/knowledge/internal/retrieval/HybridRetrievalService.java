package ma.ensias.devpilot.knowledge.internal.retrieval;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
public class HybridRetrievalService {

    private static final Logger LOGGER =
            LoggerFactory.getLogger(HybridRetrievalService.class);

    private final VectorChunkSearch vectorSearch;
    private final LexicalChunkSearch lexicalSearch;
    private final CandidateFusionService fusion;
    private final CandidateReranker reranker;
    private final KnowledgeContextBuilder contextBuilder;

    public HybridRetrievalService(
            VectorChunkSearch vectorSearch,
            LexicalChunkSearch lexicalSearch,
            CandidateFusionService fusion,
            CandidateReranker reranker,
            KnowledgeContextBuilder contextBuilder
    ) {
        this.vectorSearch = Objects.requireNonNull(vectorSearch);
        this.lexicalSearch = Objects.requireNonNull(lexicalSearch);
        this.fusion = Objects.requireNonNull(fusion);
        this.reranker = Objects.requireNonNull(reranker);
        this.contextBuilder = Objects.requireNonNull(contextBuilder);
    }

    public KnowledgeContext retrieve(RetrievalRequest request) {
        Objects.requireNonNull(request, "request is required");

        UUID requestId = UUID.randomUUID();
        long vectorStarted = System.nanoTime();
        List<RetrievalCandidate> vectorCandidates = null;
        RuntimeException vectorFailure = null;
        try {
            vectorCandidates = Objects.requireNonNull(
                    vectorSearch.search(request),
                    "Vector search results are required"
            );
        } catch (RuntimeException exception) {
            vectorFailure = exception;
        }
        long vectorDuration = elapsedMillis(vectorStarted);

        long lexicalStarted = System.nanoTime();
        List<LexicalSearchHit> lexicalCandidates = null;
        RuntimeException lexicalFailure = null;
        try {
            lexicalCandidates = Objects.requireNonNull(
                    lexicalSearch.search(request),
                    "Lexical search results are required"
            );
        } catch (RuntimeException exception) {
            lexicalFailure = exception;
        }
        long lexicalDuration = elapsedMillis(lexicalStarted);

        if (vectorFailure != null || lexicalFailure != null) {
            RuntimeException cause = vectorFailure != null
                    ? vectorFailure
                    : lexicalFailure;
            if (vectorFailure != null && lexicalFailure != null) {
                cause.addSuppressed(lexicalFailure);
            }
            LOGGER.warn(
                    "Hybrid retrieval failed requestId={} vectorMs={} lexicalMs={}",
                    requestId,
                    vectorDuration,
                    lexicalDuration
            );
            throw new HybridRetrievalException(cause);
        }

        long fusionStarted = System.nanoTime();
        List<RetrievalCandidate> reranked;
        try {
            List<RetrievalCandidate> fused = Objects.requireNonNull(
                    fusion.fuse(vectorCandidates, lexicalCandidates),
                    "Fusion results are required"
            );
            reranked = preserveRetrievedCandidates(
                    fused,
                    reranker.rerank(fused)
            );
        } catch (RuntimeException exception) {
            LOGGER.warn(
                    "Hybrid fusion or reranking failed requestId={}",
                    requestId
            );
            throw new HybridRetrievalException(exception);
        }
        List<RetrievalCandidate> selected = reranked.stream()
                .limit(request.resultLimit())
                .toList();
        long fusionDuration = elapsedMillis(fusionStarted);

        KnowledgeContext context = contextBuilder.build(
                request.query(),
                selected
        );
        LOGGER.info(
                "Hybrid retrieval completed requestId={} contextId={} "
                        + "vectorMs={} lexicalMs={} fusionMs={} "
                        + "vectorCandidates={} lexicalCandidates={} passages={}",
                requestId,
                context.contextId(),
                vectorDuration,
                lexicalDuration,
                fusionDuration,
                vectorCandidates.size(),
                lexicalCandidates.size(),
                context.passages().size()
        );
        return context;
    }

    private List<RetrievalCandidate> preserveRetrievedCandidates(
            List<RetrievalCandidate> retrieved,
            List<RetrievalCandidate> reranked
    ) {
        Objects.requireNonNull(reranked, "Reranker results are required");

        Map<UUID, RetrievalCandidate> retrievedById = new HashMap<>();
        for (RetrievalCandidate candidate : retrieved) {
            Objects.requireNonNull(candidate, "Retrieved candidate is required");
            if (retrievedById.putIfAbsent(candidate.chunkId(), candidate) != null) {
                throw new IllegalStateException(
                        "Retrieved candidate IDs must be unique"
                );
            }
        }

        Set<UUID> rerankedIds = new HashSet<>();
        List<RetrievalCandidate> preserved = new ArrayList<>(reranked.size());
        for (RetrievalCandidate candidate : reranked) {
            Objects.requireNonNull(candidate, "Reranked candidate is required");
            RetrievalCandidate original = retrievedById.get(candidate.chunkId());
            if (original == null || !rerankedIds.add(candidate.chunkId())) {
                throw new IllegalStateException(
                        "Reranker must return each retrieved chunk exactly once"
                );
            }
            preserved.add(original.withRerankScore(candidate.rerankScore()));
        }
        if (rerankedIds.size() != retrievedById.size()) {
            throw new IllegalStateException(
                    "Reranker must return each retrieved chunk exactly once"
            );
        }
        return List.copyOf(preserved);
    }

    private long elapsedMillis(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }
}
