
package ma.ensias.devpilot.knowledge.internal.persistence;

import ma.ensias.devpilot.ai.LlmService;
import ma.ensias.devpilot.knowledge.internal.chunking.KnowledgeChunk;
import ma.ensias.devpilot.knowledge.internal.embedding.EmbeddedKnowledgeChunk;
import ma.ensias.devpilot.knowledge.internal.embedding.FakeTextEmbedder;
import ma.ensias.devpilot.knowledge.internal.embedding.TextEmbedder;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
@Tag("integration")
@Import(JdbcKnowledgeChunkRepositoryIT.FakeEmbeddingConfiguration.class)
class JdbcKnowledgeChunkRepositoryIT {

    @MockitoBean
    LlmService llmService;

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

    @Autowired
    KnowledgeChunkRepository repository;

    @Autowired
    JdbcClient jdbc;

    @Test
    void insertAllPersistsChunksEmbeddingsAndMetadata() {
        UUID documentId = insertDocument();

        EmbeddedKnowledgeChunk first = embeddedChunk(
                documentId,
                0,
                "Maven dependency resolution failed",
                0,
                34,
                Map.of(
                        "title", "Maven troubleshooting",
                        "technology", "MAVEN",
                        "language", "en"
                )
        );

        EmbeddedKnowledgeChunk second = embeddedChunk(
                documentId,
                1,
                "The build cannot resolve dependencies",
                37,
                74,
                Map.of(
                        "title", "Maven troubleshooting",
                        "technology", "MAVEN"
                )
        );

        repository.insertAll(List.of(first, second));

        Integer count = jdbc.sql("""
                SELECT count(*)
                FROM document_chunk
                WHERE document_id = :documentId
                """)
                .param("documentId", documentId)
                .query(Integer.class)
                .single();

        assertThat(count).isEqualTo(2);

        Map<String, Object> persisted = jdbc.sql("""
                SELECT
                    content,
                    start_offset,
                    end_offset,
                    embedding_model,
                    embedding_dimension,
                    chunking_version,
                    vector_dims(embedding) AS vector_dimension,
                    metadata ->> 'technology' AS technology,
                    metadata ->> 'title' AS title
                FROM document_chunk
                WHERE document_id = :documentId
                  AND chunk_index = 0
                """)
                .param("documentId", documentId)
                .query((rs, rowNum) -> Map.<String, Object>of(
                        "content", rs.getString("content"),
                        "startOffset", rs.getInt("start_offset"),
                        "endOffset", rs.getInt("end_offset"),
                        "model", rs.getString("embedding_model"),
                        "dimension", rs.getInt("embedding_dimension"),
                        "vectorDimension", rs.getInt("vector_dimension"),
                        "version", rs.getString("chunking_version"),
                        "technology", rs.getString("technology"),
                        "title", rs.getString("title")
                ))
                .single();

        assertThat(persisted)
                .containsEntry("content", "Maven dependency resolution failed")
                .containsEntry("startOffset", 0)
                .containsEntry("endOffset", 34)
                .containsEntry("model", "fake-embedding")
                .containsEntry("dimension", 1536)
                .containsEntry("vectorDimension", 1536)
                .containsEntry("version", "sliding-window-v1")
                .containsEntry("technology", "MAVEN")
                .containsEntry("title", "Maven troubleshooting");
    }

    @Test
    void deleteByDocumentIdRemovesOnlyItsChunks() {
        UUID firstDocument = insertDocument();
        UUID secondDocument = insertDocument();

        repository.insertAll(List.of(
                embeddedChunk(
                        firstDocument, 0, "First document chunk",
                        0, 20, Map.of()
                )
        ));
        repository.insertAll(List.of(
                embeddedChunk(
                        secondDocument, 0, "Second document chunk",
                        0, 21, Map.of()
                )
        ));

        repository.deleteByDocumentId(firstDocument);

        Integer firstCount = countChunks(firstDocument);
        Integer secondCount = countChunks(secondDocument);

        assertThat(firstCount).isZero();
        assertThat(secondCount).isEqualTo(1);
    }

    @Test
    void failedBatchRollsBackPreviouslyInsertedChunks() {
        UUID documentId = insertDocument();
        UUID duplicatedChunkId = UUID.randomUUID();

        EmbeddedKnowledgeChunk first = embeddedChunk(
                documentId,
                0,
                "First chunk",
                0,
                11,
                Map.of(),
                duplicatedChunkId
        );

        EmbeddedKnowledgeChunk second = embeddedChunk(
                documentId,
                1,
                "Second chunk",
                12,
                24,
                Map.of(),
                duplicatedChunkId
        );

        assertThatThrownBy(() ->
                repository.insertAll(List.of(first, second))
        ).isInstanceOf(RuntimeException.class);

        assertThat(countChunks(documentId)).isZero();
    }

    @Test
    void emptyBatchDoesNothing() {
        repository.insertAll(List.of());

        Integer count = jdbc.sql("""
                SELECT count(*)
                FROM document_chunk
                """)
                .query(Integer.class)
                .single();

        assertThat(count).isNotNegative();
    }

    private UUID insertDocument() {
        UUID id = UUID.randomUUID();

        String hash = UUID.randomUUID()
                .toString()
                .replace("-", "")
                .repeat(2);

        jdbc.sql("""
                INSERT INTO knowledge_document (
                    id,
                    title,
                    technology,
                    doc_type,
                    original_filename,
                    content_hash,
                    size_bytes,
                    status,
                    active
                )
                VALUES (
                    :id,
                    'Test document',
                    'MAVEN',
                    'MARKDOWN',
                    :filename,
                    :hash,
                    100,
                    'EXTRACTED',
                    TRUE
                )
                """)
                .param("id", id)
                .param("filename", id + ".md")
                .param("hash", hash)
                .update();

        return id;
    }

    private Integer countChunks(UUID documentId) {
        return jdbc.sql("""
                SELECT count(*)
                FROM document_chunk
                WHERE document_id = :documentId
                """)
                .param("documentId", documentId)
                .query(Integer.class)
                .single();
    }

    private EmbeddedKnowledgeChunk embeddedChunk(
            UUID documentId,
            int index,
            String content,
            int startOffset,
            int endOffset,
            Map<String, String> metadata
    ) {
        return embeddedChunk(
                documentId,
                index,
                content,
                startOffset,
                endOffset,
                metadata,
                UUID.randomUUID()
        );
    }

    private EmbeddedKnowledgeChunk embeddedChunk(
            UUID documentId,
            int index,
            String content,
            int startOffset,
            int endOffset,
            Map<String, String> metadata,
            UUID chunkId
    ) {
        KnowledgeChunk chunk = new KnowledgeChunk(
                chunkId,
                documentId,
                index,
                content,
                startOffset,
                endOffset,
                metadata
        );

        float[] vector = new float[1536];
        vector[index] = 1.0f;

        return new EmbeddedKnowledgeChunk(
                chunk,
                vector,
                "fake-embedding",
                1536
        );
    }

    @TestConfiguration
    static class FakeEmbeddingConfiguration {

        @Bean
        TextEmbedder textEmbedder() {
            return new FakeTextEmbedder();
        }
    }
}
