package ma.ensias.devpilot.knowledge.internal.rag;

public class InvalidGeneratedAnswerException extends RuntimeException {

    public InvalidGeneratedAnswerException(Throwable cause) {
        super("Generated answer has an invalid format", cause);
    }

    public InvalidGeneratedAnswerException() {
        super("Generated answer has an invalid format");
    }
}
