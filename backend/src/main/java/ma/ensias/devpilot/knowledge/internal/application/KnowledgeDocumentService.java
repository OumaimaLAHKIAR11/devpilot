
package ma.ensias.devpilot.knowledge.internal.application;

import ma.ensias.devpilot.knowledge.internal.domain.KnowledgeDocument;
import ma.ensias.devpilot.knowledge.internal.persistence.IngestionJobRepository;
import ma.ensias.devpilot.knowledge.internal.persistence.KnowledgeDocumentRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.UUID;

@Service
public class KnowledgeDocumentService {

    private final KnowledgeDocumentRepository documentRepository;
    private final IngestionJobRepository jobRepository;

    public KnowledgeDocumentService(
            KnowledgeDocumentRepository documentRepository,
            IngestionJobRepository jobRepository
    ) {
        this.documentRepository =
                Objects.requireNonNull(documentRepository);
        this.jobRepository =
                Objects.requireNonNull(jobRepository);
    }

    @Transactional
    public DocumentImportResult importDocument(
            UUID jobId,
            KnowledgeDocument candidate,
            String normalizedFilename
    ) {
        Objects.requireNonNull(jobId, "jobId must not be null");
        Objects.requireNonNull(candidate, "candidate must not be null");

        if (normalizedFilename == null || normalizedFilename.isBlank()) {
            throw new IllegalArgumentException(
                    "normalizedFilename must not be blank"
            );
        }

        if (!candidate.active()) {
            throw new IllegalArgumentException(
                    "A new document candidate must be active"
            );
        }

        // 1. Acquire locks in a stable order:
        //    content hash first, filename second.
        documentRepository.lockContentHash(candidate.contentHash());
        documentRepository.lockFilename(normalizedFilename);

        // 2. Idempotence: identical active content already exists.
        var existingByHash =
                documentRepository.findActiveByHash(
                        candidate.contentHash()
                );

        if (existingByHash.isPresent()) {
            KnowledgeDocument existing = existingByHash.get();

            jobRepository.attachDocument(jobId, existing.id());

            return new DocumentImportResult(
                    existing,
                    DocumentImportOutcome.DUPLICATE
            );
        }

        // 3. Versioning: same filename, different content.
        var existingByFilename =
                documentRepository.findActiveByFilename(
                        normalizedFilename
                );

        if (existingByFilename.isPresent()) {
            KnowledgeDocument previous = existingByFilename.get();

            documentRepository.deactivate(previous.id());

            KnowledgeDocument versioned = withSupersedes(
                    candidate,
                    previous.id()
            );

            documentRepository.insert(versioned);

            jobRepository.attachDocument(jobId, versioned.id());

            return new DocumentImportResult(
                    versioned,
                    DocumentImportOutcome.VERSIONED
            );
        }

        // 4. First import.
        documentRepository.insert(candidate);

        jobRepository.attachDocument(jobId, candidate.id());

        return new DocumentImportResult(
                candidate,
                DocumentImportOutcome.CREATED
        );
    }

    private KnowledgeDocument withSupersedes(
            KnowledgeDocument candidate,
            UUID previousDocumentId
    ) {
        return new KnowledgeDocument(
                candidate.id(),
                candidate.title(),
                candidate.sourceUri(),
                candidate.docVersion(),
                candidate.technology(),
                candidate.docType(),
                candidate.language(),
                candidate.originalFilename(),
                candidate.contentHash(),
                candidate.sizeBytes(),
                candidate.extractedText(),
                candidate.extractedChars(),
                candidate.status(),
                candidate.active(),
                previousDocumentId,
                candidate.createdAt(),
                candidate.updatedAt()
        );
    }
}
