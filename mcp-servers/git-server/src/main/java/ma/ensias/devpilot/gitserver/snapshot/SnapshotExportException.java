package ma.ensias.devpilot.gitserver.snapshot;

public class SnapshotExportException extends RuntimeException {

    private final SnapshotErrorCode errorCode;

    public SnapshotExportException(SnapshotErrorCode errorCode) {
        super(errorCode.name());
        this.errorCode = errorCode;
    }

    public SnapshotExportException(
            SnapshotErrorCode errorCode,
            Throwable cause
    ) {
        super(errorCode.name(), cause);
        this.errorCode = errorCode;
    }

    public SnapshotErrorCode errorCode() {
        return errorCode;
    }
}
