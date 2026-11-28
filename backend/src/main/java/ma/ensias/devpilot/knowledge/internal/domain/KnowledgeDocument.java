package ma.ensias.devpilot.knowledge.internal.domain;

import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

public record KnowledgeDocument(
        UUID id,
        String title,
        String sourceUri,
        String docVersion,
        String technology,
        DocumentType docType,
        String language,
        String originalFilename,
        String contentHash,
        long sizeBytes,
        String extractedText,
        int extractedChars,
        DocumentStatus status,
        boolean active,
        UUID supersedesId,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {

    private static final Pattern SHA256_PATTERN =
            Pattern.compile("^[a-f0-9]{64}$");

    public KnowledgeDocument {
        Objects.requireNonNull(id, "Document id is required");
        Objects.requireNonNull(docType, "Document type is required");
        Objects.requireNonNull(status, "Document status is required");
        Objects.requireNonNull(createdAt, "createdAt is required");
        Objects.requireNonNull(updatedAt, "updatedAt is required");

        title = requireText(title, "title", 300);
        technology = requireText(technology, "technology", 30);
        originalFilename = requireText(
                originalFilename, "originalFilename", 255
        );

        sourceUri = validateOptional(sourceUri, "sourceUri", 1000);
        docVersion = validateOptional(docVersion, "docVersion", 100);
        language = validateOptional(language, "language", 10);

        if (contentHash == null
                || !SHA256_PATTERN.matcher(contentHash).matches()) {
            throw new IllegalArgumentException(
                    "contentHash must be a lowercase SHA-256 hash"
            );
        }

        if (sizeBytes <= 0) {
            throw new IllegalArgumentException(
                    "sizeBytes must be positive"
            );
        }

        if (extractedChars < 0) {
            throw new IllegalArgumentException(
                    "extractedChars cannot be negative"
            );
        }

        int actualExtractedChars =
                extractedText == null ? 0 : extractedText.length();

        if (extractedChars != actualExtractedChars) {
            throw new IllegalArgumentException(
                    "extractedChars must match extractedText.length()"
            );
        }

        if (supersedesId != null && supersedesId.equals(id)) {
            throw new IllegalArgumentException(
                    "A document cannot supersede itself"
            );
        }

        if (updatedAt.isBefore(createdAt)) {
            throw new IllegalArgumentException(
                    "updatedAt cannot be before createdAt"
            );
        }
    }

    private static String requireText(
            String value,
            String field,
            int maxLength
    ) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(
                    field + " is required"
            );
        }

        if (value.length() > maxLength) {
            throw new IllegalArgumentException(
                    field + " exceeds maximum length of " + maxLength
            );
        }

        return value;
    }

    private static String validateOptional(
            String value,
            String field,
            int maxLength
    ) {
        if (value != null && value.length() > maxLength) {
            throw new IllegalArgumentException(
                    field + " exceeds maximum length of " + maxLength
            );
        }

        return value;
    }
}