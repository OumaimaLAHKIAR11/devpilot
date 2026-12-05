package ma.ensias.devpilot.knowledge.internal.rag;

public class InvalidCitationException extends RuntimeException {

    public InvalidCitationException() {
        super("Generated answer contains an unsupported citation");
    }
}
