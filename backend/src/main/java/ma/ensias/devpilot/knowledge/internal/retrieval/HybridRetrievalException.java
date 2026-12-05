package ma.ensias.devpilot.knowledge.internal.retrieval;

public class HybridRetrievalException extends RuntimeException {

    public HybridRetrievalException(Throwable cause) {
        super("Knowledge retrieval failed", cause);
    }
}
