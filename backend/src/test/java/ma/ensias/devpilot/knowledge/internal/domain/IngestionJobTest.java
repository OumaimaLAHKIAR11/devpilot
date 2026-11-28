package ma.ensias.devpilot.knowledge.internal.domain;

import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class IngestionJobTest {

    @Test
    void shouldCreateRunningJobWithoutFinishedAt() {
        IngestionJob job = new IngestionJob(
                UUID.randomUUID(),
                null,
                "guide.pdf",
                IngestionJobStatus.RUNNING,
                null,
                null,
                OffsetDateTime.now(),
                null
        );

        assertEquals(IngestionJobStatus.RUNNING, job.status());
        assertNull(job.finishedAt());
    }

    @Test
    void shouldCreateSuccessfulJob() {
        OffsetDateTime start = OffsetDateTime.now();

        IngestionJob job = new IngestionJob(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "guide.pdf",
                IngestionJobStatus.SUCCEEDED,
                null,
                "Document persisted successfully",
                start,
                start.plusSeconds(5)
        );

        assertTrue(job.status().isTerminal());
        assertNotNull(job.finishedAt());
    }

    @Test
    void shouldRejectRunningJobWithFinishedAt() {
        OffsetDateTime now = OffsetDateTime.now();

        assertThrows(
                IllegalArgumentException.class,
                () -> new IngestionJob(
                        UUID.randomUUID(),
                        null,
                        "guide.pdf",
                        IngestionJobStatus.RUNNING,
                        null,
                        null,
                        now,
                        now.plusSeconds(1)
                )
        );
    }

    @Test
    void shouldRejectTerminalJobWithoutFinishedAt() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new IngestionJob(
                        UUID.randomUUID(),
                        null,
                        "guide.pdf",
                        IngestionJobStatus.FAILED,
                        "EXTRACTION_ERROR",
                        "Extraction failed",
                        OffsetDateTime.now(),
                        null
                )
        );
    }

    @Test
    void shouldRejectSuccessfulJobWithErrorCode() {
        OffsetDateTime start = OffsetDateTime.now();

        assertThrows(
                IllegalArgumentException.class,
                () -> new IngestionJob(
                        UUID.randomUUID(),
                        null,
                        "guide.pdf",
                        IngestionJobStatus.SUCCEEDED,
                        "ERROR",
                        null,
                        start,
                        start.plusSeconds(1)
                )
        );
    }

    @Test
    void shouldRejectSensitiveMessage() {
        OffsetDateTime start = OffsetDateTime.now();

        assertThrows(
                IllegalArgumentException.class,
                () -> new IngestionJob(
                        UUID.randomUUID(),
                        null,
                        "guide.pdf",
                        IngestionJobStatus.FAILED,
                        "PROCESSING_ERROR",
                        "password=secret123",
                        start,
                        start.plusSeconds(1)
                )
        );
    }
}