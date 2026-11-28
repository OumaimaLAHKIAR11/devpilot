package ma.ensias.devpilot.knowledge.internal.indexing;

public class DocumentIndexingRejectedException extends RuntimeException {

    private final String code;

    public DocumentIndexingRejectedException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
