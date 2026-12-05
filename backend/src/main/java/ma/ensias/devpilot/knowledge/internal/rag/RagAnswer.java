package ma.ensias.devpilot.knowledge.internal.rag;

import ma.ensias.devpilot.knowledge.api.AnswerCitation;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record RagAnswer(
        UUID answerId,
        UUID contextId,
        String answer,
        List<AnswerCitation> citations,
        boolean abstained,
        String abstentionReason,
        String model,
        String promptVersion
) {
    public RagAnswer {
        Objects.requireNonNull(answerId, "answerId is required");
        Objects.requireNonNull(contextId, "contextId is required");
        Objects.requireNonNull(answer, "answer is required");
        citations = List.copyOf(
                Objects.requireNonNull(citations, "citations are required")
        );
        if (abstained && !citations.isEmpty()) {
            throw new IllegalArgumentException(
                    "Abstained answers cannot contain citations"
            );
        }
        if (abstained && (abstentionReason == null
                || abstentionReason.isBlank())) {
            throw new IllegalArgumentException(
                    "Abstained answers require a reason"
            );
        }
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("model is required");
        }
        if (promptVersion == null || promptVersion.isBlank()) {
            throw new IllegalArgumentException("promptVersion is required");
        }
    }
}
