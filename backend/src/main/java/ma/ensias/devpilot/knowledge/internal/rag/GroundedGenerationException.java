package ma.ensias.devpilot.knowledge.internal.rag;

public class GroundedGenerationException extends RuntimeException {

    public GroundedGenerationException(Throwable cause) {
        super("Grounded answer generation failed", cause);
    }
}
