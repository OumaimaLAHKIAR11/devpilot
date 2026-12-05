package ma.ensias.devpilot.knowledge.internal.domain;

public enum DocumentStatus {
    RECEIVED,
    EXTRACTED,
    INDEXING,
    INDEXED,
    INDEXING_FAILED,
    FAILED
}