package ma.ensias.devpilot.gitserver.snapshot;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
public class SnapshotLimits {

    private final int maximumFileCount;
    private final long maximumFileSizeBytes;
    private final long maximumTotalSizeBytes;
    private final long maximumArchiveSizeBytes;
    private final Duration maximumExportDuration;
    private final int maximumConcurrentExports;

    public SnapshotLimits(
            @Value("${devpilot.snapshot.maximum-file-count:10000}")
            int maximumFileCount,
            @Value("${devpilot.snapshot.maximum-file-size-bytes:10485760}")
            long maximumFileSizeBytes,
            @Value("${devpilot.snapshot.maximum-total-size-bytes:104857600}")
            long maximumTotalSizeBytes,
            @Value("${devpilot.snapshot.maximum-archive-size-bytes:104857600}")
            long maximumArchiveSizeBytes,
            @Value("${devpilot.snapshot.maximum-export-duration:PT2M}")
            Duration maximumExportDuration,
            @Value("${devpilot.snapshot.maximum-concurrent-exports:2}")
            int maximumConcurrentExports
    ) {
        if (maximumFileCount <= 0
                || maximumFileSizeBytes <= 0
                || maximumTotalSizeBytes <= 0
                || maximumArchiveSizeBytes <= 0
                || maximumExportDuration == null
                || maximumExportDuration.isZero()
                || maximumExportDuration.isNegative()
                || maximumConcurrentExports <= 0) {
            throw new IllegalArgumentException("Snapshot limits must be positive");
        }

        this.maximumFileCount = maximumFileCount;
        this.maximumFileSizeBytes = maximumFileSizeBytes;
        this.maximumTotalSizeBytes = maximumTotalSizeBytes;
        this.maximumArchiveSizeBytes = maximumArchiveSizeBytes;
        this.maximumExportDuration = maximumExportDuration;
        this.maximumConcurrentExports = maximumConcurrentExports;
    }

    public int maximumFileCount() {
        return maximumFileCount;
    }

    public long maximumFileSizeBytes() {
        return maximumFileSizeBytes;
    }

    public long maximumTotalSizeBytes() {
        return maximumTotalSizeBytes;
    }

    public long maximumArchiveSizeBytes() {
        return maximumArchiveSizeBytes;
    }

    public Duration maximumExportDuration() {
        return maximumExportDuration;
    }

    public int maximumConcurrentExports() {
        return maximumConcurrentExports;
    }
}
