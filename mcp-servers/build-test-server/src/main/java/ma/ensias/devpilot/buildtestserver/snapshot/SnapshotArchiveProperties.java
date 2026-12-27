package ma.ensias.devpilot.buildtestserver.snapshot;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "devpilot.snapshot-archive")
public class SnapshotArchiveProperties {

    private int maximumEntryCount = 10_000;
    private long maximumFileBytes = 104_857_600L;
    private long maximumExpandedBytes = 1_073_741_824L;
    private Duration validationTimeout = Duration.ofMinutes(2);

    public int getMaximumEntryCount() {
        return maximumEntryCount;
    }

    public void setMaximumEntryCount(int maximumEntryCount) {
        this.maximumEntryCount = maximumEntryCount;
    }

    public long getMaximumFileBytes() {
        return maximumFileBytes;
    }

    public void setMaximumFileBytes(long maximumFileBytes) {
        this.maximumFileBytes = maximumFileBytes;
    }

    public long getMaximumExpandedBytes() {
        return maximumExpandedBytes;
    }

    public void setMaximumExpandedBytes(long maximumExpandedBytes) {
        this.maximumExpandedBytes = maximumExpandedBytes;
    }

    public Duration getValidationTimeout() {
        return validationTimeout;
    }

    public void setValidationTimeout(Duration validationTimeout) {
        this.validationTimeout = validationTimeout;
    }
}
