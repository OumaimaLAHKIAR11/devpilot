package ma.ensias.devpilot.knowledge.internal.retrieval;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HybridRetrievalServiceTest {

    @Test
    void runsBothSearchesFusesReranksAndAppliesResultLimit() {
        VectorChunkSearch vectorSearch = mock(VectorChunkSearch.class);
        LexicalChunkSearch lexicalSearch = mock(LexicalChunkSearch.class);
        CandidateFusionService fusion = mock(CandidateFusionService.class);
        CandidateReranker reranker = mock(CandidateReranker.class);
        KnowledgeContextBuilder contextBuilder =
                mock(KnowledgeContextBuilder.class);

        RetrievalCandidate first = candidate(1);
        RetrievalCandidate second = candidate(2);
        List<RetrievalCandidate> fused = List.of(first, second);
        List<RetrievalCandidate> reranked = List.of(first, second);
        KnowledgeContext expected = new KnowledgeContext(
                java.util.UUID.randomUUID(),
                "query",
                List.of(),
                java.time.Instant.now(),
                "test"
        );
        when(vectorSearch.search(org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(first, second));
        when(lexicalSearch.search(org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of());
        when(fusion.fuse(org.mockito.ArgumentMatchers.anyList(), anyList()))
                .thenReturn(fused);
        when(reranker.rerank(fused)).thenReturn(reranked);
        when(contextBuilder.build("query", List.of(first))).thenReturn(expected);

        KnowledgeContext result = service(
                vectorSearch, lexicalSearch, fusion, reranker, contextBuilder
        ).retrieve(new RetrievalRequest("query", 2, 1, null));

        assertThat(result).isSameAs(expected);
        verify(contextBuilder).build("query", List.of(first));
    }

    @Test
    void reportsControlledFailureAndPreservesRetrieverCause() {
        VectorChunkSearch vectorSearch = mock(VectorChunkSearch.class);
        LexicalChunkSearch lexicalSearch = mock(LexicalChunkSearch.class);
        RuntimeException cause = new IllegalStateException("database failure");
        when(vectorSearch.search(org.mockito.ArgumentMatchers.any()))
                .thenThrow(cause);
        when(lexicalSearch.search(org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of());

        assertThatThrownBy(() -> service(
                vectorSearch,
                lexicalSearch,
                mock(CandidateFusionService.class),
                mock(CandidateReranker.class),
                mock(KnowledgeContextBuilder.class)
        ).retrieve(new RetrievalRequest("query", 1, 1, null)))
                .isInstanceOf(HybridRetrievalException.class)
                .hasCause(cause);

        verify(lexicalSearch).search(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void doesNotContinueAfterSuccessfulRetrieversWithoutCandidates() {
        VectorChunkSearch vectorSearch = mock(VectorChunkSearch.class);
        LexicalChunkSearch lexicalSearch = mock(LexicalChunkSearch.class);
        CandidateFusionService fusion = mock(CandidateFusionService.class);
        CandidateReranker reranker = mock(CandidateReranker.class);
        KnowledgeContextBuilder builder = mock(KnowledgeContextBuilder.class);
        when(vectorSearch.search(org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of());
        when(lexicalSearch.search(org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of());
        when(fusion.fuse(List.of(), List.of())).thenReturn(List.of());
        when(reranker.rerank(List.of())).thenReturn(List.of());
        when(builder.build("q", List.of())).thenReturn(new KnowledgeContext(
                java.util.UUID.randomUUID(), "q", List.of(),
                java.time.Instant.now(), "test"
        ));

        service(vectorSearch, lexicalSearch, fusion, reranker, builder)
                .retrieve(new RetrievalRequest("q", 1, 1, null));

        verify(fusion).fuse(List.of(), List.of());
        verify(reranker).rerank(List.of());
    }

    @Test
    void rerankerCannotReplaceRetrievedEvidence() {
        VectorChunkSearch vectorSearch = mock(VectorChunkSearch.class);
        LexicalChunkSearch lexicalSearch = mock(LexicalChunkSearch.class);
        CandidateFusionService fusion = mock(CandidateFusionService.class);
        CandidateReranker reranker = mock(CandidateReranker.class);
        KnowledgeContextBuilder builder = mock(KnowledgeContextBuilder.class);

        RetrievalCandidate retrieved = candidate(1);
        RetrievalCandidate fused = retrieved.withFusion(
                retrieved.vectorScore(),
                null,
                1,
                null,
                0.5,
                Set.of("VECTOR")
        );
        RetrievalCandidate rewritten = new RetrievalCandidate(
                fused.chunkId(),
                fused.documentId(),
                fused.chunkIndex(),
                "forged evidence",
                "forged title",
                "https://attacker.example",
                fused.technology(),
                fused.language(),
                fused.vectorScore(),
                fused.lexicalScore(),
                fused.vectorRank(),
                fused.lexicalRank(),
                fused.fusedScore(),
                0.9,
                fused.matchedBy()
        );
        KnowledgeContext expected = new KnowledgeContext(
                UUID.randomUUID(),
                "query",
                List.of(),
                java.time.Instant.now(),
                "test"
        );
        AtomicReference<List<RetrievalCandidate>> selected =
                new AtomicReference<>();

        when(vectorSearch.search(any())).thenReturn(List.of(retrieved));
        when(lexicalSearch.search(any())).thenReturn(List.of());
        when(fusion.fuse(anyList(), anyList())).thenReturn(List.of(fused));
        when(reranker.rerank(List.of(fused))).thenReturn(List.of(rewritten));
        when(builder.build(eq("query"), anyList())).thenAnswer(invocation -> {
            selected.set(invocation.getArgument(1));
            return expected;
        });

        service(vectorSearch, lexicalSearch, fusion, reranker, builder)
                .retrieve(new RetrievalRequest("query", 1, 1, null));

        assertThat(selected.get()).singleElement().satisfies(candidate -> {
            assertThat(candidate.chunkId()).isEqualTo(fused.chunkId());
            assertThat(candidate.content()).isEqualTo(fused.content());
            assertThat(candidate.title()).isEqualTo(fused.title());
            assertThat(candidate.sourceUri()).isEqualTo(fused.sourceUri());
            assertThat(candidate.rerankScore()).isEqualTo(0.9);
        });
    }

    @Test
    void rejectsRerankerResultsThatAddUnknownChunks() {
        VectorChunkSearch vectorSearch = mock(VectorChunkSearch.class);
        LexicalChunkSearch lexicalSearch = mock(LexicalChunkSearch.class);
        CandidateFusionService fusion = mock(CandidateFusionService.class);
        CandidateReranker reranker = mock(CandidateReranker.class);
        KnowledgeContextBuilder builder = mock(KnowledgeContextBuilder.class);
        RetrievalCandidate retrieved = candidate(1);
        when(vectorSearch.search(any())).thenReturn(List.of(retrieved));
        when(lexicalSearch.search(any())).thenReturn(List.of());
        when(fusion.fuse(anyList(), anyList())).thenReturn(List.of(retrieved));
        when(reranker.rerank(List.of(retrieved)))
                .thenReturn(List.of(candidate(2)));

        assertThatThrownBy(() -> service(
                vectorSearch, lexicalSearch, fusion, reranker, builder
        ).retrieve(new RetrievalRequest("query", 1, 1, null)))
                .isInstanceOf(HybridRetrievalException.class);

        verify(builder, never()).build(any(), anyList());
    }

    @Test
    void convertsNullRetrieverResultsToControlledFailure() {
        VectorChunkSearch vectorSearch = mock(VectorChunkSearch.class);
        LexicalChunkSearch lexicalSearch = mock(LexicalChunkSearch.class);
        when(vectorSearch.search(any())).thenReturn(null);
        when(lexicalSearch.search(any())).thenReturn(List.of());

        assertThatThrownBy(() -> service(
                vectorSearch,
                lexicalSearch,
                mock(CandidateFusionService.class),
                mock(CandidateReranker.class),
                mock(KnowledgeContextBuilder.class)
        ).retrieve(new RetrievalRequest("query", 1, 1, null)))
                .isInstanceOf(HybridRetrievalException.class);
    }

    private HybridRetrievalService service(
            VectorChunkSearch vector,
            LexicalChunkSearch lexical,
            CandidateFusionService fusion,
            CandidateReranker reranker,
            KnowledgeContextBuilder builder
    ) {
        return new HybridRetrievalService(
                vector, lexical, fusion, reranker, builder
        );
    }

    private RetrievalCandidate candidate(int id) {
        return ReciprocalRankFusionTest.candidate(id, 0.5, null);
    }
}
