package ma.ensias.devpilot.knowledge.internal.ingestion;

public class IngestionRejectedException extends RuntimeException {

    private final String code;

    public IngestionRejectedException(String code, String safeMessage) {
        super(safeMessage);
        this.code = code;
    }

    public String code() {
        return code;
    }
}