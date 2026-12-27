package ma.ensias.devpilot.buildtestserver.snapshot;

public final class SnapshotArchiveValidationException extends Exception {

    public enum Code {
        INVALID_CONFIGURATION,
        INVALID_MANIFEST,
        INVALID_PATH,
        DUPLICATE_PATH,
        ENTRY_MISMATCH,
        UNSAFE_ENTRY_TYPE,
        SIZE_LIMIT_EXCEEDED,
        CHECKSUM_MISMATCH,
        INVALID_ARCHIVE,
        TIMEOUT
    }

    private final Code code;

    public SnapshotArchiveValidationException(Code code) {
        super(safeMessage(code));
        this.code = code;
    }

    public SnapshotArchiveValidationException(Code code, Throwable cause) {
        super(safeMessage(code), cause);
        this.code = code;
    }

    public Code code() {
        return code;
    }

    private static String safeMessage(Code code) {
        return switch (code) {
            case INVALID_CONFIGURATION -> "Snapshot archive validation configuration is invalid";
            case INVALID_MANIFEST -> "Snapshot manifest is invalid";
            case INVALID_PATH -> "Snapshot contains an unsafe path";
            case DUPLICATE_PATH -> "Snapshot contains duplicate or colliding paths";
            case ENTRY_MISMATCH -> "Snapshot archive entries do not match its manifest";
            case UNSAFE_ENTRY_TYPE -> "Snapshot archive contains an unsupported entry type";
            case SIZE_LIMIT_EXCEEDED -> "Snapshot archive exceeds configured size limits";
            case CHECKSUM_MISMATCH -> "Snapshot archive content does not match its manifest";
            case INVALID_ARCHIVE -> "Snapshot archive is malformed or unsupported";
            case TIMEOUT -> "Snapshot archive validation exceeded its time limit";
        };
    }
}
