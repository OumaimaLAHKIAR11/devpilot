package ma.ensias.devpilot.knowledge.api;

import ma.ensias.devpilot.knowledge.internal.rag.RagAnswer;

import java.util.List;
import java.util.UUID;

public record RagAskResponse(
        UUID answerId,
        String answer,
        List<AnswerCitation> citations,
        boolean abstained,
        String abstentionReason
) {
    public RagAskResponse {
        if (answerId == null || answer == null || citations == null) {
            throw new IllegalArgumentException(
                    "RAG response fields are required"
            );
        }
        citations = List.copyOf(citations);
        if (abstained && !citations.isEmpty()) {
            throw new IllegalArgumentException(
                    "Abstained responses cannot contain citations"
            );
        }
    }

    public static RagAskResponse from(RagAnswer answer) {
        return new RagAskResponse(
                answer.answerId(),
                answer.answer(),
                answer.citations(),
                answer.abstained(),
                answer.abstentionReason()
        );
    }
}
