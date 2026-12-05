package ma.ensias.devpilot.knowledge.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import ma.ensias.devpilot.knowledge.internal.rag.RagQuestion;

public record RagAskRequest(
        @NotBlank @Size(max = 8000) String question,
        @Size(max = 30) String technology,
        @Size(max = 10) String language
) {
    public RagQuestion toQuestion() {
        return new RagQuestion(question, technology, language);
    }
}
