package ma.ensias.devpilot.knowledge.internal.domain;

import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

public record IngestionJob(
        UUID id,
        UUID documentId,
        String filename,
        IngestionJobStatus status,
        String errorCode,
        String message,
        OffsetDateTime startedAt,
        OffsetDateTime finishedAt
) {

    private static final Pattern SENSITIVE_VALUE_PATTERN =
            Pattern.compile(
                    "(?i)(gh[pousr]_[a-z0-9]{20,}"
                            + "|AKIA[0-9A-Z]{16}"
                            + "|Bearer\\s+\\S+"
                            + "|password\\s*[:=]\\s*\\S+"
                            + "|-----BEGIN [A-Z ]*PRIVATE KEY-----)"
            );

    public IngestionJob {
        Objects.requireNonNull(id, "Job id is required");
        Objects.requireNonNull(status, "Job status is required");
        Objects.requireNonNull(startedAt, "startedAt is required");

        filename = requireText(filename, "filename", 255);
        errorCode = validateOptional(errorCode, "errorCode", 50);
        message = validateOptional(message, "message", 1000);

        if (status == IngestionJobStatus.RUNNING && finishedAt != null) {
            throw new IllegalArgumentException(
                    "A RUNNING job cannot have finishedAt"
            );
        }

        if (status.isTerminal() && finishedAt == null) {
            throw new IllegalArgumentException(
                    "A terminal job must have finishedAt"
            );
        }

        if (finishedAt != null && finishedAt.isBefore(startedAt)) {
            throw new IllegalArgumentException(
                    "finishedAt cannot be before startedAt"
            );
        }

        if (status == IngestionJobStatus.SUCCEEDED
                && errorCode != null) {
            throw new IllegalArgumentException(
                    "A successful job cannot have an errorCode"
            );
        }

        if (message != null
                && SENSITIVE_VALUE_PATTERN.matcher(message).find()) {
            throw new IllegalArgumentException(
                    "Job message contains a potentially sensitive value"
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