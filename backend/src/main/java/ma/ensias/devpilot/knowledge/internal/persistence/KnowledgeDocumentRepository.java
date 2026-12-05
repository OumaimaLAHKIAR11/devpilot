package ma.ensias.devpilot.knowledge.internal.persistence;

import ma.ensias.devpilot.knowledge.internal.domain.DocumentStatus;
import ma.ensias.devpilot.knowledge.internal.domain.KnowledgeDocument;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

public interface KnowledgeDocumentRepository {

    void insert(KnowledgeDocument document);

    Optional<KnowledgeDocument> findById(UUID id);

    Optional<KnowledgeDocument> findActiveByHash(String contentHash);

    Optional<KnowledgeDocument> findActiveByFilename(String filename);

    void deactivate(UUID documentId);

    void lockContentHash(String contentHash);

    void lockFilename(String normalizedFilename);

    void lockById(UUID documentId);

    void updateStatus(UUID documentId, DocumentStatus status);

    /**
     * Atomically moves an active document from {@code expected} to
     * {@code INDEXING}. The returned value is the new {@code updated_at},
     * which acts as the fencing token of this indexing attempt: it is
     * strictly greater than any previous token of the same document.
     *
     * @return the claim token, or empty when another caller changed the
     *         document first
     */
    Optional<OffsetDateTime> claimForIndexing(
            UUID documentId,
            DocumentStatus expected
    );

    /**
     * Atomically re-claims an active document left in {@code INDEXING} whose
     * claim is older than {@code staleAfter}, measured with the database
     * clock. A fresh token is issued, which fences off the abandoned attempt.
     *
     * @return the new claim token, or empty when the document is not in a
     *         stale {@code INDEXING} state (or another caller re-claimed it)
     */
    Optional<OffsetDateTime> reclaimStaleIndexing(
            UUID documentId,
            Duration staleAfter
    );

    /**
     * Sets {@code INDEXED} only if the attempt identified by
     * {@code claimToken} still owns the document.
     */
    boolean completeIndexing(UUID documentId, OffsetDateTime claimToken);

    /**
     * Sets {@code INDEXING_FAILED} only if the attempt identified by
     * {@code claimToken} still owns the document.
     */
    boolean failIndexing(UUID documentId, OffsetDateTime claimToken);
}
