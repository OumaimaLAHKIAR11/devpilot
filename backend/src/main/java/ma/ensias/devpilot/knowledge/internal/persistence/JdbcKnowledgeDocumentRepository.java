package ma.ensias.devpilot.knowledge.internal.persistence;

import ma.ensias.devpilot.knowledge.internal.domain.KnowledgeDocument;
import ma.ensias.devpilot.knowledge.internal.domain.DocumentStatus;
import ma.ensias.devpilot.knowledge.internal.domain.DocumentType;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcKnowledgeDocumentRepository
        implements KnowledgeDocumentRepository {

    private final JdbcClient jdbcClient;

    public JdbcKnowledgeDocumentRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public Optional<KnowledgeDocument> findActiveByHash(String contentHash) {
        return jdbcClient.sql("""
                SELECT *
                FROM knowledge_document
                WHERE content_hash = :contentHash
                  AND active = TRUE
                """)
                .param("contentHash", contentHash)
                .query(this::mapDocument)
                .optional();
    }

    @Override
    public Optional<KnowledgeDocument> findActiveByFilename(
            String normalizedFilename
    ) {
        return jdbcClient.sql("""
                SELECT *
                FROM knowledge_document
                WHERE LOWER(original_filename) = :filename
                  AND active = TRUE
                ORDER BY created_at DESC
                LIMIT 1
                """)
                .param("filename", normalizedFilename)
                .query(this::mapDocument)
                .optional();
    }

    @Override
    public Optional<KnowledgeDocument> findById(UUID id) {
        return jdbcClient.sql("""
                SELECT *
                FROM knowledge_document
                WHERE id = :id
                """)
                .param("id", id)
                .query(this::mapDocument)
                .optional();
    }

    @Override
    public void insert(KnowledgeDocument document) {
        jdbcClient.sql("""
                INSERT INTO knowledge_document (
                    id,
                    title,
                    source_uri,
                    doc_version,
                    technology,
                    doc_type,
                    language,
                    original_filename,
                    content_hash,
                    size_bytes,
                    extracted_text,
                    extracted_chars,
                    status,
                    active,
                    supersedes_id,
                    created_at,
                    updated_at
                )
                VALUES (
                    :id,
                    :title,
                    :sourceUri,
                    :docVersion,
                    :technology,
                    :docType,
                    :language,
                    :originalFilename,
                    :contentHash,
                    :sizeBytes,
                    :extractedText,
                    :extractedChars,
                    :status,
                    :active,
                    :supersedesId,
                    :createdAt,
                    :updatedAt
                )
                """)
                .param("id", document.id())
                .param("title", document.title())
                .param("sourceUri", document.sourceUri(), Types.VARCHAR)
                .param("docVersion", document.docVersion(), Types.VARCHAR)
                .param("technology", document.technology())
                .param("docType", document.docType().name())
                .param("language", document.language(), Types.VARCHAR)
                .param("originalFilename", document.originalFilename())
                .param("contentHash", document.contentHash())
                .param("sizeBytes", document.sizeBytes())
                .param("extractedText", document.extractedText(), Types.VARCHAR)
                .param("extractedChars", document.extractedChars())
                .param("status", document.status().name())
                .param("active", document.active())
                .param("supersedesId", document.supersedesId(), Types.OTHER)
                .param("createdAt", document.createdAt())
                .param("updatedAt", document.updatedAt())
                .update();
    }

    @Override
    public void deactivate(UUID id) {
        int updated = jdbcClient.sql("""
                UPDATE knowledge_document
                SET active = FALSE,
                    updated_at = GREATEST(CURRENT_TIMESTAMP, created_at)
                WHERE id = :id
                  AND active = TRUE
                """)
                .param("id", id)
                .update();

        if (updated != 1) {
            throw new IllegalStateException(
                    "Document does not exist or is already inactive: " + id
            );
        }
    }
    @Override
    public void lockContentHash(String contentHash) {
        jdbcClient.sql("""
            SELECT pg_advisory_xact_lock(
                hashtextextended(:lockKey, 0)
            )
            """)
                .param("lockKey", "hash:" + contentHash)
                .query((rs, rowNum) -> rs.getObject(1))
                .single();
    }
    @Override
    public void lockFilename(String normalizedFilename) {
        jdbcClient.sql("""
            SELECT pg_advisory_xact_lock(
                hashtextextended(:lockKey, 0)
            )
            """)
                .param("lockKey", "filename:" + normalizedFilename)
                .query((rs, rowNum) -> rs.getObject(1))
                .single();
    }

    @Override
    public void lockById(UUID documentId) {
        Objects.requireNonNull(documentId, "documentId is required");

        Optional<UUID> locked = jdbcClient.sql("""
                SELECT id
                FROM knowledge_document
                WHERE id = :id
                FOR UPDATE
                """)
                .param("id", documentId)
                .query(UUID.class)
                .optional();

        if (locked.isEmpty()) {
            throw new IllegalStateException(
                    "Document not found: " + documentId
            );
        }
    }

    @Override
    public void updateStatus(UUID documentId, DocumentStatus status) {
        Objects.requireNonNull(documentId, "documentId is required");
        Objects.requireNonNull(status, "status is required");

        int updated = jdbcClient.sql("""
                UPDATE knowledge_document
                SET status = :status,
                    updated_at = GREATEST(CURRENT_TIMESTAMP, created_at)
                WHERE id = :id
                """)
                .param("status", status.name())
                .param("id", documentId)
                .update();

        if (updated != 1) {
            throw new IllegalStateException(
                    "Document not found: " + documentId
            );
        }
    }

    /*
     * Indexing claims use knowledge_document.updated_at as a fencing token.
     * Every claim moves it strictly forward (at least one microsecond, the
     * timestamptz resolution) using the database clock only, so tokens are
     * unique per document and comparable across application instances.
     */

    @Override
    public Optional<OffsetDateTime> claimForIndexing(
            UUID documentId,
            DocumentStatus expected
    ) {
        Objects.requireNonNull(documentId, "documentId is required");
        Objects.requireNonNull(expected, "expected status is required");
        return jdbcClient.sql("""
                UPDATE knowledge_document
                SET status = 'INDEXING',
                    updated_at = GREATEST(
                        CURRENT_TIMESTAMP,
                        created_at,
                        updated_at + INTERVAL '1 microsecond'
                    )
                WHERE id = :id
                  AND status = :expected
                  AND active = TRUE
                RETURNING updated_at
                """)
                .param("id", documentId)
                .param("expected", expected.name())
                .query(OffsetDateTime.class)
                .optional();
    }

    @Override
    public Optional<OffsetDateTime> reclaimStaleIndexing(
            UUID documentId,
            Duration staleAfter
    ) {
        Objects.requireNonNull(documentId, "documentId is required");
        Objects.requireNonNull(staleAfter, "staleAfter is required");
        if (staleAfter.isNegative() || staleAfter.isZero()) {
            throw new IllegalArgumentException("staleAfter must be positive");
        }
        return jdbcClient.sql("""
                UPDATE knowledge_document
                SET updated_at = GREATEST(
                        CURRENT_TIMESTAMP,
                        updated_at + INTERVAL '1 microsecond'
                    )
                WHERE id = :id
                  AND status = 'INDEXING'
                  AND active = TRUE
                  AND updated_at < CURRENT_TIMESTAMP
                      - CAST(:staleMillis AS BIGINT) * INTERVAL '1 millisecond'
                RETURNING updated_at
                """)
                .param("id", documentId)
                .param("staleMillis", staleAfter.toMillis())
                .query(OffsetDateTime.class)
                .optional();
    }

    @Override
    public boolean completeIndexing(
            UUID documentId,
            OffsetDateTime claimToken
    ) {
        return finishIndexingAttempt(
                documentId,
                claimToken,
                DocumentStatus.INDEXED
        );
    }

    @Override
    public boolean failIndexing(UUID documentId, OffsetDateTime claimToken) {
        return finishIndexingAttempt(
                documentId,
                claimToken,
                DocumentStatus.INDEXING_FAILED
        );
    }

    private boolean finishIndexingAttempt(
            UUID documentId,
            OffsetDateTime claimToken,
            DocumentStatus next
    ) {
        Objects.requireNonNull(documentId, "documentId is required");
        Objects.requireNonNull(claimToken, "claimToken is required");
        int updated = jdbcClient.sql("""
                UPDATE knowledge_document
                SET status = :next,
                    updated_at = GREATEST(
                        CURRENT_TIMESTAMP,
                        updated_at + INTERVAL '1 microsecond'
                    )
                WHERE id = :id
                  AND status = 'INDEXING'
                  AND updated_at = :claimToken
                """)
                .param("next", next.name())
                .param("id", documentId)
                .param("claimToken", claimToken)
                .update();
        return updated == 1;
    }

    private KnowledgeDocument mapDocument(
            ResultSet rs,
            int rowNum
    ) throws SQLException {

        return new KnowledgeDocument(
                rs.getObject("id", UUID.class),
                rs.getString("title"),
                rs.getString("source_uri"),
                rs.getString("doc_version"),
                rs.getString("technology"),
                DocumentType.valueOf(rs.getString("doc_type")),
                rs.getString("language"),
                rs.getString("original_filename"),
                rs.getString("content_hash").trim(),
                rs.getLong("size_bytes"),
                rs.getString("extracted_text"),
                rs.getInt("extracted_chars"),
                DocumentStatus.valueOf(rs.getString("status")),
                rs.getBoolean("active"),
                rs.getObject("supersedes_id", UUID.class),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class)
        );
    }
}