package ma.ensias.devpilot.knowledge.internal.persistence;

import ma.ensias.devpilot.knowledge.internal.domain.DocumentStatus;
import ma.ensias.devpilot.knowledge.internal.domain.KnowledgeDocument;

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
}
