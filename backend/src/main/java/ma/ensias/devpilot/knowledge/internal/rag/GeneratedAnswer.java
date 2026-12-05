package ma.ensias.devpilot.knowledge.internal.rag;

import java.util.List;
import java.util.Objects;

public record GeneratedAnswer(
        String answerText,
        List<String> citedSourceIds,
        boolean insufficientEvidence
) {
    public GeneratedAnswer {
        citedSourceIds = List.copyOf(
                Objects.requireNonNull(citedSourceIds, "citations are required")
        );
        if (citedSourceIds.size() > 50) {
            throw new IllegalArgumentException(
                    "Generated answer contains too many citations"
            );
        }
    }
}
