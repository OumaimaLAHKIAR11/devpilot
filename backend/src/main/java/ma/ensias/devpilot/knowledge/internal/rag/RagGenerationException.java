package ma.ensias.devpilot.knowledge.internal.rag;

import java.util.UUID;

public class RagGenerationException extends RuntimeException {

    private final UUID answerId;

    public RagGenerationException(UUID answerId, Throwable cause) {
        super("Answer generation is temporarily unavailable", cause);
        this.answerId = answerId;
    }

    public UUID answerId() {
        return answerId;
    }
}
