package ma.ensias.devpilot.knowledge.internal.persistence;

import ma.ensias.devpilot.knowledge.internal.domain.IngestionJob;
import ma.ensias.devpilot.knowledge.internal.domain.IngestionJobStatus;

import java.util.Optional;
import java.util.UUID;

public interface IngestionJobRepository {

    void start(IngestionJob job);

    void attachDocument(UUID jobId, UUID documentId);

    void finish(
            UUID jobId,
            IngestionJobStatus terminalStatus,
            String errorCode,
            String safeMessage
    );

    Optional<IngestionJob> findById(UUID id);
}