
package ma.ensias.devpilot.knowledge.internal.application;

import ma.ensias.devpilot.knowledge.internal.domain.KnowledgeDocument;

import java.util.Objects;

public record DocumentImportResult(
        KnowledgeDocument document,
        DocumentImportOutcome outcome
) {

    public DocumentImportResult {
        Objects.requireNonNull(document, "document must not be null");
        Objects.requireNonNull(outcome, "outcome must not be null");
    }
}
