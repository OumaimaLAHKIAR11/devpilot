package ma.ensias.devpilot.knowledge.internal.domain;

public enum IngestionJobStatus {

    RUNNING,
    SUCCEEDED,
    REJECTED,
    FAILED;

    public boolean isTerminal() {
        return this != RUNNING;
    }
}