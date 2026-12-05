package ma.ensias.devpilot.knowledge.api;

import ma.ensias.devpilot.knowledge.internal.domain.KnowledgeDocument;

import java.time.OffsetDateTime;
import java.util.UUID;

public record KnowledgeDocumentStatusResponse(
        UUID documentId,
        String title,
        String status,
        boolean active,
        OffsetDateTime updatedAt
) {
    public static KnowledgeDocumentStatusResponse from(
            KnowledgeDocument document
    ) {
        return new KnowledgeDocumentStatusResponse(
                document.id(),
                document.title(),
                document.status().name(),
                document.active(),
                document.updatedAt()
        );
    }
}
