package ma.ensias.devpilot.knowledge.internal.retrieval;

public class KnowledgeRetrievalException extends RuntimeException {

    public KnowledgeRetrievalException(String message, Throwable cause) {
        super(message, cause);
    }

    public KnowledgeRetrievalException(String message) {
        super(message);
    }
}
