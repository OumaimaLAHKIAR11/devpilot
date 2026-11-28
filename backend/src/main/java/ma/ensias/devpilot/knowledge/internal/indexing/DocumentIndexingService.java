package ma.ensias.devpilot.knowledge.internal.indexing;

import ma.ensias.devpilot.knowledge.internal.domain.DocumentStatus;
import ma.ensias.devpilot.knowledge.internal.domain.KnowledgeDocument;
import ma.ensias.devpilot.knowledge.internal.embedding.DocumentChunkEmbeddingService;
import ma.ensias.devpilot.knowledge.internal.embedding.EmbeddedKnowledgeChunk;
import ma.ensias.devpilot.knowledge.internal.persistence.KnowledgeChunkRepository;
import ma.ensias.devpilot.knowledge.internal.persistence.KnowledgeDocumentRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class DocumentIndexingService {

    private final KnowledgeDocumentRepository documents;
    private final KnowledgeChunkRepository chunks;
    private final DocumentChunkEmbeddingService embeddings;
    private final TransactionTemplate writeTransaction;

    public DocumentIndexingService(
            KnowledgeDocumentRepository documents,
            KnowledgeChunkRepository chunks,
            DocumentChunkEmbeddingService embeddings,
            PlatformTransactionManager transactionManager
    ) {
        this.documents = Objects.requireNonNull(documents);
        this.chunks = Objects.requireNonNull(chunks);
        this.embeddings = Objects.requireNonNull(embeddings);

        this.writeTransaction = new TransactionTemplate(
                Objects.requireNonNull(transactionManager)
        );
        this.writeTransaction.setPropagationBehavior(
                TransactionDefinition.PROPAGATION_REQUIRES_NEW
        );
    }

    public DocumentIndexingResult index(UUID documentId) {
        Objects.requireNonNull(documentId, "documentId is required");

        KnowledgeDocument document = documents.findById(documentId)
                .orElseThrow(() -> new DocumentIndexingRejectedException(
                        "DOCUMENT_NOT_FOUND",
                        "Document not found"
                ));

        ensureIndexable(document);

        List<EmbeddedKnowledgeChunk> prepared =
                embeddings.prepare(document);

        writeTransaction.executeWithoutResult(status ->
                persist(document, prepared)
        );

        return new DocumentIndexingResult(
                documentId,
                prepared.size()
        );
    }

    private void persist(
            KnowledgeDocument snapshot,
            List<EmbeddedKnowledgeChunk> prepared
    ) {
        documents.lockById(snapshot.id());

        KnowledgeDocument locked = documents.findById(snapshot.id())
                .orElseThrow(() -> new DocumentIndexingRejectedException(
                        "DOCUMENT_NOT_FOUND",
                        "Document not found"
                ));

        ensureIndexable(locked);

        if (!Objects.equals(
                locked.extractedText(),
                snapshot.extractedText()
        )) {
            throw new DocumentIndexingRejectedException(
                    "DOCUMENT_CHANGED",
                    "Document text changed before indexing"
            );
        }

        chunks.deleteByDocumentId(locked.id());
        chunks.insertAll(prepared);
        documents.updateStatus(locked.id(), DocumentStatus.INDEXED);
    }

    private void ensureIndexable(KnowledgeDocument document) {
        if (!document.active()) {
            throw new DocumentIndexingRejectedException(
                    "DOCUMENT_INACTIVE",
                    "Inactive documents cannot be indexed"
            );
        }

        if (document.status() != DocumentStatus.EXTRACTED
                && document.status() != DocumentStatus.INDEXED) {
            throw new DocumentIndexingRejectedException(
                    "DOCUMENT_NOT_ELIGIBLE",
                    "Only extracted documents can be indexed"
            );
        }

        if (document.extractedText() == null
                || document.extractedText().isBlank()) {
            throw new DocumentIndexingRejectedException(
                    "EMPTY_DOCUMENT",
                    "Document has no extracted text"
            );
        }
    }
}
