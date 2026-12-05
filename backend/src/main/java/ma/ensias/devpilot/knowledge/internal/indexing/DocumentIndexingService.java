package ma.ensias.devpilot.knowledge.internal.indexing;

import ma.ensias.devpilot.knowledge.internal.domain.DocumentStatus;
import ma.ensias.devpilot.knowledge.internal.domain.IngestionJob;
import ma.ensias.devpilot.knowledge.internal.domain.IngestionJobStatus;
import ma.ensias.devpilot.knowledge.internal.domain.KnowledgeDocument;
import ma.ensias.devpilot.knowledge.internal.embedding.DocumentChunkEmbeddingService;
import ma.ensias.devpilot.knowledge.internal.embedding.EmbeddedKnowledgeChunk;
import ma.ensias.devpilot.knowledge.internal.persistence.KnowledgeChunkRepository;
import ma.ensias.devpilot.knowledge.internal.persistence.KnowledgeDocumentRepository;
import ma.ensias.devpilot.knowledge.internal.persistence.IngestionJobRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/**
 * Explicit, synchronous document indexing.
 *
 * <p>Each attempt claims the document ({@code -> INDEXING}) and receives a
 * fencing token (the document's {@code updated_at} after the claim). The
 * final {@code INDEXED} or {@code INDEXING_FAILED} transition only applies
 * while the document still carries that token, so an attempt that has been
 * superseded can never commit chunks or overwrite a newer attempt's outcome.
 *
 * <p>A document left in {@code INDEXING} by an interrupted attempt (for
 * example an application crash) is re-claimed on the next index request
 * once its claim is older than {@code devpilot.knowledge.indexing.stale-after}.
 */
@Service
public class DocumentIndexingService {

    static final String JOB_STARTED_MESSAGE = "Document indexing started";
    static final String INTERRUPTED_ERROR_CODE = "INDEXING_INTERRUPTED";
    static final String INTERRUPTED_MESSAGE =
            "Document indexing was interrupted and superseded by a new attempt";

    private static final Logger LOGGER =
            LoggerFactory.getLogger(DocumentIndexingService.class);

    private final KnowledgeDocumentRepository documents;
    private final KnowledgeChunkRepository chunks;
    private final DocumentChunkEmbeddingService embeddings;
    private final IngestionJobRepository jobs;
    private final TransactionTemplate writeTransaction;
    private final Duration staleAfter;

    public DocumentIndexingService(
            KnowledgeDocumentRepository documents,
            KnowledgeChunkRepository chunks,
            DocumentChunkEmbeddingService embeddings,
            IngestionJobRepository jobs,
            PlatformTransactionManager transactionManager,
            @Value("${devpilot.knowledge.indexing.stale-after:PT15M}")
            Duration staleAfter
    ) {
        this.documents = Objects.requireNonNull(documents);
        this.chunks = Objects.requireNonNull(chunks);
        this.embeddings = Objects.requireNonNull(embeddings);
        this.jobs = Objects.requireNonNull(jobs);
        this.staleAfter = Objects.requireNonNull(staleAfter);
        if (staleAfter.isNegative() || staleAfter.isZero()) {
            throw new IllegalArgumentException(
                    "devpilot.knowledge.indexing.stale-after must be positive"
            );
        }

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

        if (!document.active()) {
            throw new DocumentIndexingRejectedException(
                    "DOCUMENT_INACTIVE",
                    "Inactive documents cannot be indexed"
            );
        }
        if (document.status() == DocumentStatus.INDEXED) {
            return alreadyIndexed(documentId);
        }

        Optional<OffsetDateTime> claim;
        if (document.status() == DocumentStatus.INDEXING) {
            claim = reclaimStaleIndexing(documentId);
        } else {
            ensureIndexable(document);
            claim = documents.claimForIndexing(documentId, document.status());
        }
        if (claim.isEmpty()) {
            return resolveLostClaim(documentId);
        }
        OffsetDateTime claimToken = claim.get();

        UUID jobId = null;
        try {
            jobId = startIndexingJob(document);
            KnowledgeDocument indexingDocument = documents.findById(documentId)
                    .orElseThrow(() -> new DocumentIndexingRejectedException(
                            "DOCUMENT_NOT_FOUND",
                            "Document not found"
                    ));
            List<EmbeddedKnowledgeChunk> prepared =
                    embeddings.prepare(indexingDocument);
            UUID completedJobId = jobId;

            writeTransaction.executeWithoutResult(status ->
                    persist(indexingDocument, prepared, completedJobId, claimToken)
            );

            LOGGER.info(
                    "Document indexing completed documentId={} chunks={}",
                    documentId,
                    prepared.size()
            );
            return new DocumentIndexingResult(
                    documentId,
                    prepared.size(),
                    false,
                    jobId
            );
        } catch (RuntimeException exception) {
            boolean markedFailed = false;
            try {
                markedFailed = documents.failIndexing(documentId, claimToken);
            } catch (RuntimeException statusFailure) {
                exception.addSuppressed(statusFailure);
            }
            LOGGER.warn(
                    "Document indexing failed documentId={} causeType={} "
                            + "statusUpdated={}",
                    documentId,
                    exception.getClass().getSimpleName(),
                    markedFailed
            );
            if (jobId != null) {
                try {
                    jobs.finish(
                            jobId,
                            IngestionJobStatus.FAILED,
                            "INDEXING_FAILED",
                            "Document indexing failed"
                    );
                } catch (RuntimeException jobFailure) {
                    exception.addSuppressed(jobFailure);
                }
            }
            throw new DocumentIndexingFailedException(
                    documentId,
                    jobId,
                    exception
            );
        }
    }

    /**
     * Re-claims a stale {@code INDEXING} document and closes the abandoned
     * attempt's job in the same transaction. Empty when the current claim is
     * still fresh, i.e. potentially owned by a live attempt.
     */
    private Optional<OffsetDateTime> reclaimStaleIndexing(UUID documentId) {
        Optional<OffsetDateTime> reclaimed = writeTransaction.execute(status -> {
            Optional<OffsetDateTime> token =
                    documents.reclaimStaleIndexing(documentId, staleAfter);
            if (token.isPresent()) {
                int closedJobs = jobs.failRunningJobs(
                        documentId,
                        JOB_STARTED_MESSAGE,
                        INTERRUPTED_ERROR_CODE,
                        INTERRUPTED_MESSAGE
                );
                LOGGER.warn(
                        "Recovered stale document indexing documentId={} "
                                + "staleAfter={} abandonedJobs={}",
                        documentId,
                        staleAfter,
                        closedJobs
                );
            }
            return token;
        });
        return reclaimed == null ? Optional.empty() : reclaimed;
    }

    /**
     * Another caller changed the document between our read and our claim.
     */
    private DocumentIndexingResult resolveLostClaim(UUID documentId) {
        DocumentStatus currentStatus = documents.findById(documentId)
                .map(KnowledgeDocument::status)
                .orElseThrow(() -> new DocumentIndexingRejectedException(
                        "DOCUMENT_NOT_FOUND",
                        "Document not found"
                ));
        if (currentStatus == DocumentStatus.INDEXED) {
            return alreadyIndexed(documentId);
        }
        if (currentStatus == DocumentStatus.INDEXING) {
            throw new DocumentIndexingRejectedException(
                    "INDEXING_IN_PROGRESS",
                    "Document indexing is already in progress"
            );
        }
        throw new DocumentIndexingRejectedException(
                "DOCUMENT_NOT_ELIGIBLE",
                "Document state changed before indexing could start"
        );
    }

    private DocumentIndexingResult alreadyIndexed(UUID documentId) {
        return new DocumentIndexingResult(
                documentId,
                chunks.countByDocumentId(documentId),
                true,
                null
        );
    }

    private UUID startIndexingJob(KnowledgeDocument document) {
        UUID jobId = UUID.randomUUID();
        OffsetDateTime startedAt = OffsetDateTime.now(ZoneOffset.UTC);
        jobs.start(new IngestionJob(
                jobId,
                document.id(),
                document.originalFilename(),
                IngestionJobStatus.RUNNING,
                null,
                JOB_STARTED_MESSAGE,
                startedAt,
                null
        ));
        return jobId;
    }

    private void persist(
            KnowledgeDocument snapshot,
            List<EmbeddedKnowledgeChunk> prepared,
            UUID jobId,
            OffsetDateTime claimToken
    ) {
        documents.lockById(snapshot.id());

        KnowledgeDocument locked = documents.findById(snapshot.id())
                .orElseThrow(() -> new DocumentIndexingRejectedException(
                        "DOCUMENT_NOT_FOUND",
                        "Document not found"
                ));

        if (!locked.active()
                || locked.status() != DocumentStatus.INDEXING) {
            throw new DocumentIndexingRejectedException(
                    "DOCUMENT_NOT_ELIGIBLE",
                    "Document is no longer eligible for indexing"
            );
        }
        if (!locked.updatedAt().isEqual(claimToken)) {
            throw new DocumentIndexingRejectedException(
                    "INDEXING_SUPERSEDED",
                    "Indexing attempt was superseded by a newer attempt"
            );
        }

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
        if (!documents.completeIndexing(locked.id(), claimToken)) {
            // Unreachable while the row lock is held; kept as a guard so a
            // replacement can never commit without its INDEXED transition.
            throw new IllegalStateException(
                    "Indexing claim was lost before completion"
            );
        }
        jobs.finish(
                jobId,
                IngestionJobStatus.SUCCEEDED,
                null,
                "Document indexing completed"
        );
    }

    private void ensureIndexable(KnowledgeDocument document) {
        if (!document.active()) {
            throw new DocumentIndexingRejectedException(
                    "DOCUMENT_INACTIVE",
                    "Inactive documents cannot be indexed"
            );
        }

        if (document.status() != DocumentStatus.EXTRACTED
                && document.status() != DocumentStatus.INDEXING_FAILED) {
            throw new DocumentIndexingRejectedException(
                    "DOCUMENT_NOT_ELIGIBLE",
                    "Only extracted or failed-indexing documents can be indexed"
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
