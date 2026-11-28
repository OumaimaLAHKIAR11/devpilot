package ma.ensias.devpilot.knowledge.internal.ingestion;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import ma.ensias.devpilot.knowledge.internal.application.DocumentImportResult;
import ma.ensias.devpilot.knowledge.internal.application.KnowledgeDocumentService;
import ma.ensias.devpilot.knowledge.internal.config.KnowledgeIngestionProperties;
import ma.ensias.devpilot.knowledge.internal.domain.ContentHasher;
import ma.ensias.devpilot.knowledge.internal.domain.DocumentStatus;
import ma.ensias.devpilot.knowledge.internal.domain.DocumentType;
import ma.ensias.devpilot.knowledge.internal.domain.FilenameNormalizer;
import ma.ensias.devpilot.knowledge.internal.domain.IngestionJob;
import ma.ensias.devpilot.knowledge.internal.domain.IngestionJobStatus;
import ma.ensias.devpilot.knowledge.internal.domain.KnowledgeDocument;
import ma.ensias.devpilot.knowledge.internal.persistence.IngestionJobRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class DocumentIngestionService {

    private static final Set<String> SUPPORTED_EXTENSIONS =
            Set.of("txt", "md", "markdown", "pdf");

    private final DocumentTextExtractor extractor;
    private final SecretMasker secretMasker;
    private final KnowledgeIngestionProperties properties;
    private final IngestionJobRepository jobs;
    private final KnowledgeDocumentService documents;
    private final TransactionTemplate independentTransaction;

    public DocumentIngestionService(
            DocumentTextExtractor extractor,
            SecretMasker secretMasker,
            KnowledgeIngestionProperties properties,
            IngestionJobRepository jobs,
            KnowledgeDocumentService documents,
            PlatformTransactionManager transactionManager
    ) {
        this.extractor = Objects.requireNonNull(extractor);
        this.secretMasker = Objects.requireNonNull(secretMasker);
        this.properties = Objects.requireNonNull(properties);
        this.jobs = Objects.requireNonNull(jobs);
        this.documents = Objects.requireNonNull(documents);

        this.independentTransaction =
                new TransactionTemplate(transactionManager);

        this.independentTransaction.setPropagationBehavior(
                TransactionDefinition.PROPAGATION_REQUIRES_NEW
        );
    }

    public IngestionResult ingest(IngestionCommand command) {
        Objects.requireNonNull(command, "command must not be null");

        String jobFilename = safeJobFilename(command.filename());
        UUID jobId = createRunningJob(jobFilename);

        try {
            validateCommand(command);

            String normalizedFilename =
                    FilenameNormalizer.normalize(command.filename());

            byte[] originalBytes = command.content();

            // Hash calculé sur les octets originaux, jamais sur le texte extrait.
            String contentHash = ContentHasher.sha256(originalBytes);

            ExtractedContent extracted = extractor.extract(
                    normalizedFilename,
                    originalBytes
            );

            String cleanedText = TextCleaner.clean(extracted.text());

            if (cleanedText.isBlank()) {
                throw rejected(
                        "EMPTY_EXTRACTED_CONTENT",
                        "The extracted document contains no usable text"
                );
            }

// Masquage uniquement après avoir vérifié que le texte est exploitable.
            String maskedText = secretMasker.mask(cleanedText);

            if (maskedText == null || maskedText.isBlank()) {
                throw rejected(
                        "EMPTY_EXTRACTED_CONTENT",
                        "The extracted document contains no usable text"
                );
            }

            if (maskedText.length() > properties.maxExtractedTextChars()) {
                throw rejected(
                        "EXTRACTED_TEXT_TOO_LARGE",
                        "The extracted document exceeds the configured text limit"
                );
            }

            OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

            KnowledgeDocument candidate = new KnowledgeDocument(
                    UUID.randomUUID(),
                    command.title().trim(),
                    command.sourceUri(),
                    command.sourceVersion(),
                    command.technology().trim(),
                    documentType(normalizedFilename),
                    normalizeOptional(command.language()),
                    normalizedFilename,
                    contentHash,
                    originalBytes.length,
                    maskedText,
                    maskedText.length(),
                    DocumentStatus.EXTRACTED,
                    true,
                    null,
                    now,
                    now
            );

            // L'appel passe par le proxy Spring de KnowledgeDocumentService.
            // Sa transaction englobe insertion, versioning et rattachement du job.
            DocumentImportResult imported = documents.importDocument(
                    jobId,
                    candidate,
                    normalizedFilename
            );

            finishJob(
                    jobId,
                    IngestionJobStatus.SUCCEEDED,
                    null,
                    "Document ingestion completed"
            );

            return new IngestionResult(
                    jobId,
                    imported.document().id(),
                    IngestionJobStatus.SUCCEEDED,
                    imported.outcome()
            );

        } catch (IngestionRejectedException exception) {
            finishJob(
                    jobId,
                    IngestionJobStatus.REJECTED,
                    exception.code(),
                    exception.getMessage()
            );

            throw exception;

        } catch (RuntimeException exception) {
            finishJob(
                    jobId,
                    IngestionJobStatus.FAILED,
                    "INGESTION_FAILED",
                    "Document ingestion failed"
            );

            throw new IngestionFailedException(
                    jobId,
                    "Document ingestion failed",
                    exception
            );
        }
    }

    private UUID createRunningJob(String filename) {
        UUID jobId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        IngestionJob job = new IngestionJob(
                jobId,
                null,
                filename,
                IngestionJobStatus.RUNNING,
                null,
                null,
                now,
                null
        );

        independentTransaction.executeWithoutResult(
                status -> jobs.start(job)
        );

        return jobId;
    }

    private void finishJob(
            UUID jobId,
            IngestionJobStatus status,
            String errorCode,
            String safeMessage
    ) {
        independentTransaction.executeWithoutResult(
                transactionStatus -> jobs.finish(
                        jobId,
                        status,
                        errorCode,
                        safeMessage
                )
        );
    }

    private void validateCommand(IngestionCommand command) {
        byte[] content = command.content();

        if (content.length == 0) {
            throw rejected(
                    "EMPTY_FILE",
                    "The uploaded file is empty"
            );
        }

        if (content.length > properties.maxFileSizeBytes()) {
            throw rejected(
                    "FILE_TOO_LARGE",
                    "The uploaded file exceeds the configured size limit"
            );
        }

        String normalizedFilename;

        try {
            normalizedFilename =
                    FilenameNormalizer.normalize(command.filename());
        } catch (IllegalArgumentException exception) {
            throw rejected(
                    "INVALID_FILENAME",
                    "The uploaded filename is invalid"
            );
        }

        String extension = extensionOf(normalizedFilename);

        if (!properties.allowedExtensions().contains(extension)
                || !SUPPORTED_EXTENSIONS.contains(extension)) {
            throw rejected(
                    "UNSUPPORTED_FILE_TYPE",
                    "This file type is not supported"
            );
        }

        validateLength(command.title(), 300, "title");
        validateLength(command.sourceUri(), 1000, "sourceUri");
        validateLength(command.sourceVersion(), 100, "sourceVersion");
        validateLength(command.technology(), 30, "technology");
        validateLength(command.language(), 10, "language");
    }

    private void validateLength(
            String value,
            int maxLength,
            String field
    ) {
        if (value != null && value.length() > maxLength) {
            throw rejected(
                    "INVALID_METADATA",
                    "The metadata field '" + field
                            + "' exceeds its maximum length"
            );
        }
    }

    private static String extensionOf(String filename) {
        int dot = filename.lastIndexOf('.');

        if (dot < 0 || dot == filename.length() - 1) {
            return "";
        }

        return filename.substring(dot + 1)
                .toLowerCase(Locale.ROOT);
    }

    private static DocumentType documentType(String filename) {
        String extension = extensionOf(filename);

        return switch (extension) {
            case "md", "markdown" -> DocumentType.MARKDOWN;
            case "txt" -> DocumentType.TEXT;
            case "pdf" -> DocumentType.PDF;
            default -> throw new IllegalArgumentException(
                    "Unsupported document type"
            );
        };
    }

    private static String normalizeOptional(String value) {
        return value == null || value.isBlank()
                ? null
                : value.trim();
    }

    private static String safeJobFilename(String filename) {
        if (filename == null || filename.isBlank()) {
            return "invalid-upload";
        }

        String basename = filename.replace('\\', '/');
        basename = basename.substring(basename.lastIndexOf('/') + 1);
        basename = basename.trim();

        if (basename.isBlank()) {
            return "invalid-upload";
        }

        if (basename.length() > 255) {
            basename = basename.substring(basename.length() - 255);
        }

        return basename;
    }

    private static IngestionRejectedException rejected(
            String code,
            String message
    ) {
        return new IngestionRejectedException(code, message);
    }
}