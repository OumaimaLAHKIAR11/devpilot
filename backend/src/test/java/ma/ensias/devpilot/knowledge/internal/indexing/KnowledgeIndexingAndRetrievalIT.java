package ma.ensias.devpilot.knowledge.internal.indexing;

import ma.ensias.devpilot.ai.LlmService;
import ma.ensias.devpilot.knowledge.internal.chunking.KnowledgeChunk;
import ma.ensias.devpilot.knowledge.internal.domain.DocumentStatus;
import ma.ensias.devpilot.knowledge.internal.embedding.EmbeddedKnowledgeChunk;
import ma.ensias.devpilot.knowledge.internal.embedding.TextEmbedder;
import ma.ensias.devpilot.knowledge.internal.persistence.ChunkSearchHit;
import ma.ensias.devpilot.knowledge.internal.persistence.KnowledgeChunkRepository;
import ma.ensias.devpilot.knowledge.internal.retrieval.KnowledgeRetrievalService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
@Tag("integration")
class KnowledgeIndexingAndRetrievalIT {

    private static final int EMBEDDING_DIMENSION = 1536;

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:pg16")
                    .asCompatibleSubstituteFor("postgres")
    );

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @MockitoBean
    LlmService llmService;

    @MockitoBean
    TextEmbedder embedder;

    @Autowired
    DocumentIndexingService indexing;

    @Autowired
    KnowledgeRetrievalService retrieval;

    @Autowired
    KnowledgeChunkRepository chunks;

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void configureEmbedder() {
        when(embedder.dimension()).thenReturn(EMBEDDING_DIMENSION);
        when(embedder.modelId()).thenReturn("integration-test-embedding");
        when(embedder.embed(anyString())).thenReturn(vector(0));
        doAnswer(invocation -> {
            List<String> texts = invocation.getArgument(0);
            List<float[]> vectors = new ArrayList<>(texts.size());
            for (int i = 0; i < texts.size(); i++) {
                vectors.add(vector(0));
            }
            return vectors;
        }).when(embedder).embedAll(anyList());
    }

    @Test
    void searchRanksByCosineAndFiltersTechnologyAndEligibleDocuments() {
        UUID maven = insertDocument(
                "Maven search guide", "MAVEN", DocumentStatus.INDEXED, true, null
        );
        UUID spring = insertDocument(
                "Spring search guide", "SPRING", DocumentStatus.INDEXED, true, null
        );
        UUID inactive = insertDocument(
                "Inactive guide", "MAVEN", DocumentStatus.INDEXED, false, null
        );
        UUID notIndexed = insertDocument(
                "Pending guide", "MAVEN", DocumentStatus.EXTRACTED, true, null
        );

        chunks.insertAll(List.of(
                embeddedChunk(maven, 0, "cosine match", vector(0)),
                embeddedChunk(maven, 1, "orthogonal result", vector(1))
        ));
        chunks.insertAll(List.of(
                embeddedChunk(spring, 0, "other technology match", vector(0))
        ));
        chunks.insertAll(List.of(
                embeddedChunk(inactive, 0, "inactive match", vector(0))
        ));
        chunks.insertAll(List.of(
                embeddedChunk(notIndexed, 0, "not indexed match", vector(0))
        ));

        List<ChunkSearchHit> mavenResults = retrieval.search(
                "dependency resolution",
                10,
                "MAVEN"
        );

        assertThat(mavenResults)
                .hasSize(2)
                .extracting(ChunkSearchHit::content)
                .containsExactly("cosine match", "orthogonal result");
        assertThat(mavenResults.get(0).similarity()).isEqualTo(1.0);
        assertThat(mavenResults.get(1).similarity()).isEqualTo(0.0);
        assertThat(mavenResults.get(0))
                .satisfies(hit -> {
                    assertThat(hit.documentId()).isEqualTo(maven);
                    assertThat(hit.chunkIndex()).isZero();
                    assertThat(hit.title()).isEqualTo("Maven search guide");
                    assertThat(hit.sourceUri()).isEqualTo(
                            "https://example.test/" + maven
                    );
                    assertThat(hit.technology()).isEqualTo("MAVEN");
                    assertThat(hit.language()).isEqualTo("en");
                });

        List<ChunkSearchHit> limitedResults = retrieval.search(
                "dependency resolution",
                1,
                "MAVEN"
        );

        assertThat(limitedResults).hasSize(1);
        assertThat(limitedResults.getFirst().similarity()).isEqualTo(1.0);
        assertThat(limitedResults.getFirst().content())
                .isEqualTo("cosine match");
    }

    @Test
    void indexingReplacesPreviousChunksAndMarksDocumentIndexed() {
        String text = "A complete document prepared for vector indexing.";
        UUID documentId = insertDocument(
                "Indexing guide", "JAVA", DocumentStatus.EXTRACTED, true, text
        );
        chunks.insertAll(List.of(
                embeddedChunk(documentId, 0, "previous indexed content", vector(3))
        ));

        DocumentIndexingResult result = indexing.index(documentId);

        assertThat(result.documentId()).isEqualTo(documentId);
        assertThat(result.chunkCount()).isPositive();
        assertThat(countChunks(documentId)).isEqualTo(result.chunkCount());
        assertThat(chunkContents(documentId))
                .containsExactly(text)
                .doesNotContain("previous indexed content");
        assertThat(documentStatus(documentId)).isEqualTo("INDEXED");
        assertThat(latestIndexingJobStatus(documentId)).isEqualTo("SUCCEEDED");
        DocumentIndexingResult repeated = indexing.index(documentId);
        assertThat(repeated.alreadyIndexed()).isTrue();
        assertThat(repeated.chunkCount()).isEqualTo(result.chunkCount());
        verify(embedder, times(1)).embedAll(anyList());

        Map<String, Object> stored = jdbc.sql("""
                SELECT start_offset, end_offset, metadata ->> 'technology' AS technology,
                       vector_dims(embedding) AS dimension
                FROM document_chunk
                WHERE document_id = :documentId
                """)
                .param("documentId", documentId)
                .query((rs, rowNum) -> Map.<String, Object>of(
                        "startOffset", rs.getInt("start_offset"),
                        "endOffset", rs.getInt("end_offset"),
                        "technology", rs.getString("technology"),
                        "dimension", rs.getInt("dimension")
                ))
                .single();

        assertThat(stored)
                .containsEntry("startOffset", 0)
                .containsEntry("endOffset", text.length())
                .containsEntry("technology", "JAVA")
                .containsEntry("dimension", EMBEDDING_DIMENSION);
    }

    @Test
    void indexingRollsBackChunkReplacementAndStatusOnDatabaseFailure() {
        String text = "This document triggers a failed chunk insertion.";
        UUID documentId = insertDocument(
                "Rollback guide", "JAVA", DocumentStatus.EXTRACTED, true, text
        );
        chunks.insertAll(List.of(
                embeddedChunk(documentId, 0, "previous chunk survives", vector(2))
        ));

        String suffix = UUID.randomUUID().toString().replace("-", "");
        String functionName = "fail_chunk_insert_" + suffix;
        String triggerName = "fail_chunk_insert_trigger_" + suffix;
        createFailingInsertTrigger(functionName, triggerName, documentId);

        try {
            assertThatThrownBy(() -> indexing.index(documentId))
                    .isInstanceOf(RuntimeException.class);
        } finally {
            jdbc.sql("DROP TRIGGER IF EXISTS " + triggerName
                    + " ON document_chunk").update();
            jdbc.sql("DROP FUNCTION IF EXISTS " + functionName + "()").update();
        }

        assertThat(documentStatus(documentId)).isEqualTo("INDEXING_FAILED");
        assertThat(latestIndexingJobStatus(documentId)).isEqualTo("FAILED");
        assertThat(chunkContents(documentId))
                .containsExactly("previous chunk survives");

        assertThat(indexing.index(documentId).alreadyIndexed()).isFalse();
        assertThat(documentStatus(documentId)).isEqualTo("INDEXED");
        assertThat(latestIndexingJobStatus(documentId)).isEqualTo("SUCCEEDED");
        assertThat(chunkContents(documentId))
                .containsExactly(text);
    }

    @Test
    void indexingRejectsInactiveAndIneligibleDocumentsWithoutWriting() {
        UUID inactive = insertDocument(
                "Inactive indexing guide",
                "JAVA",
                DocumentStatus.INDEXED,
                false,
                "Inactive document text."
        );
        UUID received = insertDocument(
                "Received indexing guide",
                "JAVA",
                DocumentStatus.RECEIVED,
                true,
                null
        );
        chunks.insertAll(List.of(
                embeddedChunk(inactive, 0, "inactive previous chunk", vector(0))
        ));

        assertThatThrownBy(() -> indexing.index(inactive))
                .isInstanceOfSatisfying(
                        DocumentIndexingRejectedException.class,
                        exception -> assertThat(exception.code())
                                .isEqualTo("DOCUMENT_INACTIVE")
                );
        assertThatThrownBy(() -> indexing.index(received))
                .isInstanceOfSatisfying(
                        DocumentIndexingRejectedException.class,
                        exception -> assertThat(exception.code())
                                .isEqualTo("DOCUMENT_NOT_ELIGIBLE")
                );

        assertThat(documentStatus(inactive)).isEqualTo("INDEXED");
        assertThat(chunkContents(inactive))
                .containsExactly("inactive previous chunk");
        assertThat(countChunks(received)).isZero();
        verify(embedder, never()).embedAll(anyList());
    }

    @Test
    void embeddingFailureCanBeRetriedWithoutLosingExistingChunks()
            throws Exception {
        UUID documentId = insertDocument(
                "Embedding failure guide",
                "JAVA",
                DocumentStatus.EXTRACTED,
                true,
                "Text whose embedding will fail."
        );
        chunks.insertAll(List.of(
                embeddedChunk(documentId, 0, "old chunk remains", vector(2))
        ));
        doThrow(new IllegalStateException("embedding unavailable"))
                .when(embedder).embedAll(anyList());

        assertThatThrownBy(() -> indexing.index(documentId))
                .isInstanceOf(DocumentIndexingFailedException.class)
                .hasMessage("Document indexing failed");

        assertThat(documentStatus(documentId)).isEqualTo("INDEXING_FAILED");
        assertThat(latestIndexingJobStatus(documentId)).isEqualTo("FAILED");
        assertThat(chunkContents(documentId)).containsExactly("old chunk remains");

        doAnswer(invocation -> {
            List<String> texts = invocation.getArgument(0);
            List<float[]> vectors = new ArrayList<>(texts.size());
            for (int i = 0; i < texts.size(); i++) {
                vectors.add(vector(0));
            }
            return vectors;
        }).when(embedder).embedAll(anyList());
        DocumentIndexingResult retry = indexing.index(documentId);
        assertThat(retry.alreadyIndexed()).isFalse();
        assertThat(documentStatus(documentId)).isEqualTo("INDEXED");
        assertThat(latestIndexingJobStatus(documentId)).isEqualTo("SUCCEEDED");
        assertThat(chunkContents(documentId))
                .containsExactly("Text whose embedding will fail.");
    }

    @Test
    void concurrentIndexRequestDoesNotStartAnotherEmbedding() throws Exception {
        UUID documentId = insertDocument(
                "Concurrent indexing guide",
                "JAVA",
                DocumentStatus.EXTRACTED,
                true,
                "A controlled document for concurrent indexing."
        );
        CountDownLatch embeddingStarted = new CountDownLatch(1);
        CountDownLatch allowEmbedding = new CountDownLatch(1);
        when(embedder.embedAll(anyList())).thenAnswer(invocation -> {
            embeddingStarted.countDown();
            if (!allowEmbedding.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("test timed out");
            }
            List<String> texts = invocation.getArgument(0);
            List<float[]> vectors = new ArrayList<>(texts.size());
            for (int i = 0; i < texts.size(); i++) {
                vectors.add(vector(0));
            }
            return vectors;
        });

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            var firstIndex = executor.submit(() -> indexing.index(documentId));
            assertThat(embeddingStarted.await(10, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> indexing.index(documentId))
                    .isInstanceOfSatisfying(
                            DocumentIndexingRejectedException.class,
                            exception -> assertThat(exception.code())
                                    .isEqualTo("INDEXING_IN_PROGRESS")
                    );
            allowEmbedding.countDown();
            assertThat(firstIndex.get(10, TimeUnit.SECONDS).alreadyIndexed())
                    .isFalse();
            assertThat(documentStatus(documentId)).isEqualTo("INDEXED");
            verify(embedder, times(1)).embedAll(anyList());
        } finally {
            allowEmbedding.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void staleIndexingDocumentIsRecoveredOnNextIndexRequest() {
        String text = "Recovered document after an interrupted indexing run.";
        UUID documentId = insertDocument(
                "Interrupted indexing guide",
                "JAVA",
                DocumentStatus.INDEXING,
                true,
                text
        );
        chunks.insertAll(List.of(
                embeddedChunk(documentId, 0, "previous chunk", vector(2))
        ));
        UUID abandonedJob = insertRunningJob(
                documentId, "Document indexing started"
        );
        UUID unrelatedJob = insertRunningJob(
                documentId, "Document ingestion started"
        );
        backdateClaim(documentId);

        DocumentIndexingResult result = indexing.index(documentId);

        assertThat(result.alreadyIndexed()).isFalse();
        assertThat(result.jobId()).isNotNull().isNotEqualTo(abandonedJob);
        assertThat(documentStatus(documentId)).isEqualTo("INDEXED");
        assertThat(chunkContents(documentId)).containsExactly(text);
        assertThat(jobStatus(abandonedJob)).isEqualTo("FAILED");
        assertThat(jobErrorCode(abandonedJob)).isEqualTo("INDEXING_INTERRUPTED");
        assertThat(jobStatus(result.jobId())).isEqualTo("SUCCEEDED");
        assertThat(jobStatus(unrelatedJob)).isEqualTo("RUNNING");
        verify(embedder, times(1)).embedAll(anyList());
    }

    @Test
    void freshIndexingClaimIsNeverTreatedAsStale() {
        UUID documentId = insertDocument(
                "Active indexing guide",
                "JAVA",
                DocumentStatus.INDEXING,
                true,
                "A document whose indexing claim is still fresh."
        );
        UUID runningJob = insertRunningJob(
                documentId, "Document indexing started"
        );

        assertThatThrownBy(() -> indexing.index(documentId))
                .isInstanceOfSatisfying(
                        DocumentIndexingRejectedException.class,
                        exception -> assertThat(exception.code())
                                .isEqualTo("INDEXING_IN_PROGRESS")
                );

        assertThat(documentStatus(documentId)).isEqualTo("INDEXING");
        assertThat(jobStatus(runningJob)).isEqualTo("RUNNING");
        verify(embedder, never()).embedAll(anyList());
    }

    @Test
    void supersededAttemptCannotCommitOrOverwriteTheRecoveringAttempt()
            throws Exception {
        String text = "Text indexed by the recovering attempt only.";
        UUID documentId = insertDocument(
                "Superseded indexing guide",
                "JAVA",
                DocumentStatus.EXTRACTED,
                true,
                text
        );
        chunks.insertAll(List.of(
                embeddedChunk(documentId, 0, "previous chunk", vector(2))
        ));
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        CountDownLatch releaseSecond = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        doAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                firstStarted.countDown();
                awaitOrFail(releaseFirst);
            } else {
                secondStarted.countDown();
                awaitOrFail(releaseSecond);
            }
            return vectorsFor(invocation.getArgument(0));
        }).when(embedder).embedAll(anyList());

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<DocumentIndexingResult> first =
                    executor.submit(() -> indexing.index(documentId));
            assertThat(firstStarted.await(10, TimeUnit.SECONDS)).isTrue();

            // The first attempt now looks abandoned (e.g. its node hung).
            backdateClaim(documentId);
            Future<DocumentIndexingResult> second =
                    executor.submit(() -> indexing.index(documentId));
            assertThat(secondStarted.await(10, TimeUnit.SECONDS)).isTrue();

            // The superseded attempt resumes while the new one owns the claim.
            releaseFirst.countDown();
            assertThatThrownBy(() -> first.get(10, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .cause()
                    .isInstanceOfSatisfying(
                            DocumentIndexingFailedException.class,
                            failure -> {
                                assertThat(failure.getCause())
                                        .isInstanceOfSatisfying(
                                                DocumentIndexingRejectedException.class,
                                                rejected -> assertThat(rejected.code())
                                                        .isEqualTo("INDEXING_SUPERSEDED")
                                        );
                                assertThat(jobStatus(failure.jobId()))
                                        .isEqualTo("FAILED");
                                assertThat(jobErrorCode(failure.jobId()))
                                        .isEqualTo("INDEXING_INTERRUPTED");
                            }
                    );
            assertThat(documentStatus(documentId)).isEqualTo("INDEXING");
            assertThat(chunkContents(documentId))
                    .containsExactly("previous chunk");

            releaseSecond.countDown();
            DocumentIndexingResult recovered = second.get(10, TimeUnit.SECONDS);
            assertThat(recovered.alreadyIndexed()).isFalse();
            assertThat(jobStatus(recovered.jobId())).isEqualTo("SUCCEEDED");
            assertThat(documentStatus(documentId)).isEqualTo("INDEXED");
            assertThat(chunkContents(documentId)).containsExactly(text);
            verify(embedder, times(2)).embedAll(anyList());
        } finally {
            releaseFirst.countDown();
            releaseSecond.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void concurrentRecoveryOfStaleDocumentHasSingleWinner() throws Exception {
        UUID documentId = insertDocument(
                "Concurrent recovery guide",
                "JAVA",
                DocumentStatus.INDEXING,
                true,
                "A stale document recovered by two instances at once."
        );
        UUID abandonedJob = insertRunningJob(
                documentId, "Document indexing started"
        );
        backdateClaim(documentId);
        CountDownLatch releaseEmbedding = new CountDownLatch(1);
        doAnswer(invocation -> {
            awaitOrFail(releaseEmbedding);
            return vectorsFor(invocation.getArgument(0));
        }).when(embedder).embedAll(anyList());

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<CompletableFuture<Object>> attempts = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                attempts.add(CompletableFuture.supplyAsync(() -> {
                    awaitOrFail(go);
                    return indexing.index(documentId);
                }, executor).handle((result, error) ->
                        error == null ? result : unwrap(error)));
            }
            go.countDown();
            // The loser is rejected without waiting for the winner's embedding.
            CompletableFuture.anyOf(attempts.toArray(CompletableFuture[]::new))
                    .get(10, TimeUnit.SECONDS);
            releaseEmbedding.countDown();

            List<Object> outcomes = new ArrayList<>();
            for (CompletableFuture<Object> attempt : attempts) {
                outcomes.add(attempt.get(10, TimeUnit.SECONDS));
            }
            assertThat(outcomes)
                    .filteredOn(DocumentIndexingResult.class::isInstance)
                    .hasSize(1);
            assertThat(outcomes)
                    .filteredOn(DocumentIndexingRejectedException.class::isInstance)
                    .singleElement()
                    .extracting(o -> ((DocumentIndexingRejectedException) o).code())
                    .isEqualTo("INDEXING_IN_PROGRESS");
            assertThat(documentStatus(documentId)).isEqualTo("INDEXED");
            assertThat(jobErrorCode(abandonedJob)).isEqualTo("INDEXING_INTERRUPTED");
            assertThat(indexingJobStatuses(documentId))
                    .containsExactlyInAnyOrder("FAILED", "SUCCEEDED");
            verify(embedder, times(1)).embedAll(anyList());
        } finally {
            go.countDown();
            releaseEmbedding.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void failureWhileMarkingDocumentIndexedRollsBackChunkReplacement() {
        String text = "Replacement that must not survive a failed status update.";
        UUID documentId = insertDocument(
                "Status failure guide", "JAVA", DocumentStatus.EXTRACTED, true, text
        );
        chunks.insertAll(List.of(
                embeddedChunk(documentId, 0, "previous chunk survives", vector(2))
        ));

        String[] trigger = createFailingUpdateTrigger(
                "knowledge_document",
                "NEW.id = '" + documentId + "'::uuid AND NEW.status = 'INDEXED'"
        );
        try {
            assertThatThrownBy(() -> indexing.index(documentId))
                    .isInstanceOf(DocumentIndexingFailedException.class);
        } finally {
            dropTrigger(trigger);
        }

        assertThat(documentStatus(documentId)).isEqualTo("INDEXING_FAILED");
        assertThat(latestIndexingJobStatus(documentId)).isEqualTo("FAILED");
        assertThat(chunkContents(documentId))
                .containsExactly("previous chunk survives");

        assertThat(indexing.index(documentId).alreadyIndexed()).isFalse();
        assertThat(documentStatus(documentId)).isEqualTo("INDEXED");
        assertThat(chunkContents(documentId)).containsExactly(text);
    }

    @Test
    void failureWhileCompletingJobRollsBackChunkReplacement() {
        String text = "Replacement that must not survive a failed job update.";
        UUID documentId = insertDocument(
                "Job failure guide", "JAVA", DocumentStatus.EXTRACTED, true, text
        );
        chunks.insertAll(List.of(
                embeddedChunk(documentId, 0, "previous chunk survives", vector(2))
        ));

        String[] trigger = createFailingUpdateTrigger(
                "knowledge_ingestion_job",
                "NEW.document_id = '" + documentId
                        + "'::uuid AND NEW.status = 'SUCCEEDED'"
        );
        try {
            assertThatThrownBy(() -> indexing.index(documentId))
                    .isInstanceOf(DocumentIndexingFailedException.class);
        } finally {
            dropTrigger(trigger);
        }

        assertThat(documentStatus(documentId)).isEqualTo("INDEXING_FAILED");
        assertThat(latestIndexingJobStatus(documentId)).isEqualTo("FAILED");
        assertThat(chunkContents(documentId))
                .containsExactly("previous chunk survives");

        assertThat(indexing.index(documentId).alreadyIndexed()).isFalse();
        assertThat(documentStatus(documentId)).isEqualTo("INDEXED");
        assertThat(latestIndexingJobStatus(documentId)).isEqualTo("SUCCEEDED");
        assertThat(chunkContents(documentId)).containsExactly(text);
    }

    private static void awaitOrFail(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("test timed out");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    private static Object unwrap(Throwable error) {
        return error instanceof CompletionException && error.getCause() != null
                ? error.getCause()
                : error;
    }

    private List<float[]> vectorsFor(List<String> texts) {
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (int i = 0; i < texts.size(); i++) {
            vectors.add(vector(0));
        }
        return vectors;
    }

    private UUID insertRunningJob(UUID documentId, String message) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO knowledge_ingestion_job (
                    id, document_id, filename, status, message, started_at
                )
                VALUES (
                    :id, :documentId, 'interrupted.md', 'RUNNING', :message,
                    now() - INTERVAL '1 hour'
                )
                """)
                .param("id", id)
                .param("documentId", documentId)
                .param("message", message)
                .update();
        return id;
    }

    /** Simulates a claim taken long before the stale-after threshold. */
    private void backdateClaim(UUID documentId) {
        jdbc.sql("""
                UPDATE knowledge_document
                SET created_at = LEAST(created_at, now() - INTERVAL '2 hours'),
                    updated_at = now() - INTERVAL '1 hour'
                WHERE id = :documentId
                """)
                .param("documentId", documentId)
                .update();
    }

    private String jobStatus(UUID jobId) {
        return jdbc.sql("SELECT status FROM knowledge_ingestion_job WHERE id = :id")
                .param("id", jobId)
                .query(String.class)
                .single();
    }

    private String jobErrorCode(UUID jobId) {
        return jdbc.sql(
                        "SELECT error_code FROM knowledge_ingestion_job WHERE id = :id"
                )
                .param("id", jobId)
                .query(String.class)
                .single();
    }

    private List<String> indexingJobStatuses(UUID documentId) {
        return jdbc.sql("""
                SELECT status
                FROM knowledge_ingestion_job
                WHERE document_id = :documentId
                  AND (message LIKE 'Document indexing%'
                       OR error_code = 'INDEXING_INTERRUPTED')
                """)
                .param("documentId", documentId)
                .query(String.class)
                .list();
    }

    private String[] createFailingUpdateTrigger(String table, String condition) {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String functionName = "fail_update_" + suffix;
        String triggerName = "fail_update_trigger_" + suffix;
        jdbc.sql("""
                CREATE FUNCTION %s() RETURNS trigger AS $$
                BEGIN
                    RAISE EXCEPTION 'intentional indexing integration failure';
                END;
                $$ LANGUAGE plpgsql
                """.formatted(functionName))
                .update();
        jdbc.sql("""
                CREATE TRIGGER %s
                BEFORE UPDATE ON %s
                FOR EACH ROW WHEN (%s)
                EXECUTE FUNCTION %s()
                """.formatted(triggerName, table, condition, functionName))
                .update();
        return new String[] {triggerName, table, functionName};
    }

    private void dropTrigger(String[] trigger) {
        jdbc.sql("DROP TRIGGER IF EXISTS " + trigger[0] + " ON " + trigger[1])
                .update();
        jdbc.sql("DROP FUNCTION IF EXISTS " + trigger[2] + "()").update();
    }

    private UUID insertDocument(
            String title,
            String technology,
            DocumentStatus status,
            boolean active,
            String extractedText
    ) {
        UUID id = UUID.randomUUID();
        String hash = id.toString().replace("-", "").repeat(2);
        String filename = id + ".md";

        jdbc.sql("""
                INSERT INTO knowledge_document (
                    id, title, source_uri, technology, doc_type, language,
                    original_filename, content_hash, size_bytes, extracted_text,
                    extracted_chars, status, active
                )
                VALUES (
                    :id, :title, :sourceUri, :technology, 'MARKDOWN', 'en',
                    :filename, :hash, 100, :extractedText, :extractedChars,
                    :status, :active
                )
                """)
                .param("id", id)
                .param("title", title)
                .param("sourceUri", "https://example.test/" + id)
                .param("technology", technology)
                .param("filename", filename)
                .param("hash", hash)
                .param("extractedText", extractedText)
                .param(
                        "extractedChars",
                        extractedText == null ? 0 : extractedText.length()
                )
                .param("status", status.name())
                .param("active", active)
                .update();

        return id;
    }

    private EmbeddedKnowledgeChunk embeddedChunk(
            UUID documentId,
            int index,
            String content,
            float[] vector
    ) {
        KnowledgeChunk chunk = new KnowledgeChunk(
                UUID.randomUUID(),
                documentId,
                index,
                content,
                0,
                content.length(),
                Map.of("technology", "JAVA")
        );

        return new EmbeddedKnowledgeChunk(
                chunk,
                vector,
                "integration-test-embedding",
                EMBEDDING_DIMENSION
        );
    }

    private float[] vector(int index) {
        float[] vector = new float[EMBEDDING_DIMENSION];
        vector[index] = 1.0f;
        return vector;
    }

    private int countChunks(UUID documentId) {
        return jdbc.sql("""
                SELECT count(*)
                FROM document_chunk
                WHERE document_id = :documentId
                """)
                .param("documentId", documentId)
                .query(Integer.class)
                .single();
    }

    private List<String> chunkContents(UUID documentId) {
        return jdbc.sql("""
                SELECT content
                FROM document_chunk
                WHERE document_id = :documentId
                ORDER BY chunk_index
                """)
                .param("documentId", documentId)
                .query(String.class)
                .list();
    }

    private String documentStatus(UUID documentId) {
        return jdbc.sql("""
                SELECT status
                FROM knowledge_document
                WHERE id = :documentId
                """)
                .param("documentId", documentId)
                .query(String.class)
                .single();
    }

    private String latestIndexingJobStatus(UUID documentId) {
        return jdbc.sql("""
                SELECT status
                FROM knowledge_ingestion_job
                WHERE document_id = :documentId
                  AND message LIKE 'Document indexing%'
                ORDER BY started_at DESC
                LIMIT 1
                """)
                .param("documentId", documentId)
                .query(String.class)
                .single();
    }

    private void createFailingInsertTrigger(
            String functionName,
            String triggerName,
            UUID documentId
    ) {
        jdbc.sql("""
                CREATE FUNCTION %s() RETURNS trigger AS $$
                BEGIN
                    IF NEW.document_id = '%s'::uuid THEN
                        RAISE EXCEPTION 'intentional indexing integration failure';
                    END IF;
                    RETURN NEW;
                END;
                $$ LANGUAGE plpgsql
                """.formatted(functionName, documentId))
                .update();

        jdbc.sql("""
                CREATE TRIGGER %s
                BEFORE INSERT ON document_chunk
                FOR EACH ROW EXECUTE FUNCTION %s()
                """.formatted(triggerName, functionName))
                .update();
    }
}
