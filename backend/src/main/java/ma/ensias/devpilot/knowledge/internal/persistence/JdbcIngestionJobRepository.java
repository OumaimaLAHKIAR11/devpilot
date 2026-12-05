
package ma.ensias.devpilot.knowledge.internal.persistence;

import ma.ensias.devpilot.knowledge.internal.domain.IngestionJob;
import ma.ensias.devpilot.knowledge.internal.domain.IngestionJobStatus;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

@Repository
public class JdbcIngestionJobRepository
        implements IngestionJobRepository {

    private final JdbcClient jdbcClient;

    private static final Pattern SENSITIVE_VALUE_PATTERN =
            Pattern.compile(
                    "(?i)(gh[pousr]_[a-z0-9]{20,}"
                            + "|AKIA[0-9A-Z]{16}"
                            + "|Bearer\\s+\\S+"
                            + "|password\\s*[:=]\\s*\\S+"
                            + "|-----BEGIN [A-Z ]*PRIVATE KEY-----)"
            );

    public JdbcIngestionJobRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public void start(IngestionJob job) {

        if (job.status() != IngestionJobStatus.RUNNING) {
            throw new IllegalArgumentException(
                    "A new ingestion job must have RUNNING status"
            );
        }

        jdbcClient.sql("""
                INSERT INTO knowledge_ingestion_job (
                    id,
                    document_id,
                    filename,
                    status,
                    error_code,
                    message,
                    started_at,
                    finished_at
                )
                VALUES (
                    :id,
                    :documentId,
                    :filename,
                    :status,
                    :errorCode,
                    :message,
                    :startedAt,
                    :finishedAt
                )
                """)
                .param("id", job.id())
                .param("documentId", job.documentId(), Types.OTHER)
                .param("filename", job.filename())
                .param("status", job.status().name())
                .param("errorCode", job.errorCode(), Types.VARCHAR)
                .param("message", job.message(), Types.VARCHAR)
                .param("startedAt", job.startedAt())
                .param("finishedAt", job.finishedAt(),
                        Types.TIMESTAMP_WITH_TIMEZONE)
                .update();
    }

    @Override
    public void attachDocument(UUID jobId, UUID documentId) {

        int updated = jdbcClient.sql("""
                UPDATE knowledge_ingestion_job
                SET document_id = :documentId
                WHERE id = :jobId
                  AND status = 'RUNNING'
                """)
                .param("documentId", documentId)
                .param("jobId", jobId)
                .update();

        if (updated != 1) {
            throw new IllegalStateException(
                    "Job does not exist or is not RUNNING: " + jobId
            );
        }
    }

    @Override
    public void finish(
            UUID jobId,
            IngestionJobStatus terminalStatus,
            String errorCode,
            String safeMessage
    ) {

        if (terminalStatus == null || !terminalStatus.isTerminal()) {
            throw new IllegalArgumentException(
                    "A terminal job status is required"
            );
        }

        if (terminalStatus == IngestionJobStatus.SUCCEEDED
                && errorCode != null) {
            throw new IllegalArgumentException(
                    "A successful job cannot have an error code"
            );
        }

        if (errorCode != null && errorCode.length() > 50) {
            throw new IllegalArgumentException(
                    "errorCode exceeds maximum length of 50"
            );
        }

        if (safeMessage != null && safeMessage.length() > 1000) {
            throw new IllegalArgumentException(
                    "message exceeds maximum length of 1000"
            );
        }

        // Prevent potentially sensitive values from being persisted.
        if (safeMessage != null
                && SENSITIVE_VALUE_PATTERN.matcher(safeMessage).find()) {
            throw new IllegalArgumentException(
                    "Job message contains a potentially sensitive value"
            );
        }

        int updated = jdbcClient.sql("""
                UPDATE knowledge_ingestion_job
                SET status = :status,
                    error_code = :errorCode,
                    message = :message,
                    finished_at = GREATEST(CURRENT_TIMESTAMP, started_at)
                WHERE id = :id
                  AND status = 'RUNNING'
                """)
                .param("status", terminalStatus.name())
                .param("errorCode", errorCode, Types.VARCHAR)
                .param("message", safeMessage, Types.VARCHAR)
                .param("id", jobId)
                .update();

        if (updated != 1) {
            throw new IllegalStateException(
                    "Job does not exist or is already finalized: " + jobId
            );
        }
    }

    @Override
    public int failRunningJobs(
            UUID documentId,
            String runningMessage,
            String errorCode,
            String safeMessage
    ) {
        Objects.requireNonNull(documentId, "documentId is required");
        Objects.requireNonNull(runningMessage, "runningMessage is required");
        Objects.requireNonNull(errorCode, "errorCode is required");
        Objects.requireNonNull(safeMessage, "safeMessage is required");
        return jdbcClient.sql("""
                UPDATE knowledge_ingestion_job
                SET status = 'FAILED',
                    error_code = :errorCode,
                    message = :message,
                    finished_at = GREATEST(CURRENT_TIMESTAMP, started_at)
                WHERE document_id = :documentId
                  AND status = 'RUNNING'
                  AND message = :runningMessage
                """)
                .param("errorCode", errorCode)
                .param("message", safeMessage)
                .param("documentId", documentId)
                .param("runningMessage", runningMessage)
                .update();
    }

    @Override
    public Optional<IngestionJob> findById(UUID id) {

        return jdbcClient.sql("""
                SELECT *
                FROM knowledge_ingestion_job
                WHERE id = :id
                """)
                .param("id", id)
                .query(this::mapJob)
                .optional();
    }

    private IngestionJob mapJob(
            ResultSet rs,
            int rowNum
    ) throws SQLException {

        return new IngestionJob(
                rs.getObject("id", UUID.class),
                rs.getObject("document_id", UUID.class),
                rs.getString("filename"),
                IngestionJobStatus.valueOf(rs.getString("status")),
                rs.getString("error_code"),
                rs.getString("message"),
                rs.getObject("started_at", OffsetDateTime.class),
                rs.getObject("finished_at", OffsetDateTime.class)
        );
    }
}
