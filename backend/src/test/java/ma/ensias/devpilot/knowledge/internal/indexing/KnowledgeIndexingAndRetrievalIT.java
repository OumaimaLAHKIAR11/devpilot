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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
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
        when(embedder.embedAll(anyList())).thenAnswer(invocation -> {
            List<String> texts = invocation.getArgument(0);
            List<float[]> vectors = new ArrayList<>(texts.size());
            for (int i = 0; i < texts.size(); i++) {
                vectors.add(vector(0));
            }
            return vectors;
        });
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

        assertThat(documentStatus(documentId)).isEqualTo("EXTRACTED");
        assertThat(chunkContents(documentId))
                .containsExactly("previous chunk survives");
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
    void embeddingFailureLeavesExistingIndexUntouched() {
        UUID documentId = insertDocument(
                "Embedding failure guide",
                "JAVA",
                DocumentStatus.INDEXED,
                true,
                "Text whose embedding will fail."
        );
        chunks.insertAll(List.of(
                embeddedChunk(documentId, 0, "old chunk remains", vector(2))
        ));
        doThrow(new IllegalStateException("embedding unavailable"))
                .when(embedder).embedAll(anyList());

        assertThatThrownBy(() -> indexing.index(documentId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("embedding unavailable");

        assertThat(documentStatus(documentId)).isEqualTo("INDEXED");
        assertThat(chunkContents(documentId)).containsExactly("old chunk remains");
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
