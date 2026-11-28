
package ma.ensias.devpilot.knowledge.internal.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import ma.ensias.devpilot.knowledge.internal.embedding.EmbeddedKnowledgeChunk;
import ma.ensias.devpilot.knowledge.internal.chunking.KnowledgeChunk;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Repository
public class JdbcKnowledgeChunkRepository
        implements KnowledgeChunkRepository {

    private static final String CHUNKING_VERSION = "sliding-window-v1";

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    public JdbcKnowledgeChunkRepository(
            JdbcClient jdbcClient,
            ObjectMapper objectMapper
    ) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional
    public void deleteByDocumentId(UUID documentId) {
        Objects.requireNonNull(documentId, "documentId is required");

        jdbcClient.sql("""
                DELETE FROM document_chunk
                WHERE document_id = :documentId
                """)
                .param("documentId", documentId)
                .update();
    }

    @Override
    @Transactional
    public void insertAll(List<EmbeddedKnowledgeChunk> chunks) {
        Objects.requireNonNull(chunks, "chunks must not be null");

        if (chunks.isEmpty()) {
            return;
        }

        validateBatch(chunks);

        for (EmbeddedKnowledgeChunk embedded : chunks) {
            insertOne(embedded);
        }
    }

    @Override
    public List<ChunkSearchHit> search(
            float[] queryEmbedding,
            int limit,
            String technology
    ) {
        if (queryEmbedding == null || queryEmbedding.length == 0) {
            throw new IllegalArgumentException(
                    "query embedding is required"
            );
        }

        if (limit < 1) {
            throw new IllegalArgumentException(
                    "limit must be positive"
            );
        }

        String vectorLiteral = PgVectors.literal(queryEmbedding);
        String normalizedTechnology = technology == null
                || technology.isBlank()
                ? null
                : technology;

        String sql = """
                SELECT
                    c.document_id,
                    c.id AS chunk_id,
                    c.chunk_index,
                    c.content,
                    d.title,
                    d.source_uri,
                    d.technology,
                    d.language,
                    1 - (c.embedding <=> CAST(:queryVector AS vector))
                        AS similarity
                FROM document_chunk c
                JOIN knowledge_document d ON d.id = c.document_id
                WHERE d.active = TRUE
                  AND d.status = 'INDEXED'
                """;

        if (normalizedTechnology != null) {
            sql += """
                      AND d.technology = :technology
                    """;
        }

        sql += """
                ORDER BY c.embedding <=> CAST(:queryVector AS vector)
                LIMIT :limit
                """;

        var query = jdbcClient.sql(sql)
                .param("queryVector", vectorLiteral)
                .param("limit", limit);

        if (normalizedTechnology != null) {
            query = query.param("technology", normalizedTechnology);
        }

        return query.query(this::mapHit).list();
    }

    private ChunkSearchHit mapHit(ResultSet rs, int rowNum)
            throws SQLException {
        return new ChunkSearchHit(
                rs.getObject("document_id", UUID.class),
                rs.getObject("chunk_id", UUID.class),
                rs.getInt("chunk_index"),
                rs.getString("content"),
                rs.getString("title"),
                rs.getString("source_uri"),
                rs.getString("technology"),
                rs.getString("language"),
                rs.getDouble("similarity")
        );
    }

    private void insertOne(EmbeddedKnowledgeChunk embedded) {
        KnowledgeChunk chunk = embedded.chunk();

        String metadataJson = serializeMetadata(chunk);

        jdbcClient.sql("""
                INSERT INTO document_chunk (
                    id,
                    document_id,
                    chunk_index,
                    section_title,
                    content,
                    token_estimate,
                    embedding,
                    embedding_model,
                    embedding_dimension,
                    chunking_version,
                    start_offset,
                    end_offset,
                    metadata
                )
                VALUES (
                    :id,
                    :documentId,
                    :chunkIndex,
                    :sectionTitle,
                    :content,
                    :tokenEstimate,
                    CAST(:embedding AS vector),
                    :embeddingModel,
                    :embeddingDimension,
                    :chunkingVersion,
                    :startOffset,
                    :endOffset,
                    CAST(:metadata AS jsonb)
                )
                """)
                .param("id", chunk.id())
                .param("documentId", chunk.documentId())
                .param("chunkIndex", chunk.chunkIndex())
                .param(
                        "sectionTitle",
                        chunk.metadata().get("sectionTitle"),
                        Types.VARCHAR
                )
                .param("content", chunk.content())
                .param("tokenEstimate", null, Types.INTEGER)
                .param(
                        "embedding",
                        PgVectors.literal(embedded.embedding())
                )
                .param("embeddingModel", embedded.embeddingModel())
                .param("embeddingDimension", embedded.embeddingDimension())
                .param("chunkingVersion", CHUNKING_VERSION)
                .param("startOffset", chunk.startOffset())
                .param("endOffset", chunk.endOffset())
                .param("metadata", metadataJson)
                .update();
    }

    private void validateBatch(List<EmbeddedKnowledgeChunk> chunks) {
        UUID documentId = null;
        Set<Integer> indexes = new HashSet<>();

        for (EmbeddedKnowledgeChunk embedded : chunks) {
            Objects.requireNonNull(
                    embedded,
                    "Embedded chunk must not be null"
            );

            KnowledgeChunk chunk = embedded.chunk();

            if (documentId == null) {
                documentId = chunk.documentId();
            } else if (!documentId.equals(chunk.documentId())) {
                throw new IllegalArgumentException(
                        "All chunks must belong to the same document"
                );
            }

            if (!indexes.add(chunk.chunkIndex())) {
                throw new IllegalArgumentException(
                        "Duplicate chunk index: " + chunk.chunkIndex()
                );
            }
        }
    }

    private String serializeMetadata(KnowledgeChunk chunk) {
        try {
            return objectMapper.writeValueAsString(chunk.metadata());
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(
                    "Unable to serialize chunk metadata",
                    exception
            );
        }
    }
}
