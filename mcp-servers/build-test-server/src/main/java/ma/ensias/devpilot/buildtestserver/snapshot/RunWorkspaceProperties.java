package ma.ensias.devpilot.buildtestserver.snapshot;

import java.nio.file.Path;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Aggregate reservations and concurrency limits are process-local. A crash may leave run
 * directories behind, and multiple server instances need external disk quotas or coordination.
 */
@ConfigurationProperties(prefix = "devpilot.run-workspace")
public class RunWorkspaceProperties {

    private Path root = Path.of(
            System.getProperty("java.io.tmpdir"),
            "devpilot-run-workspaces"
    );
    private Duration extractionTimeout = Duration.ofMinutes(2);
    private Duration operationCloseWaitTimeout = Duration.ofMinutes(5);
    private int maximumPathDepth = 32;
    private int maximumComponentBytes = 255;
    private int maximumRelativePathBytes = 240;
    private int maximumConcurrentMaterializations = 2;
    private long maximumRunBytes = 1_073_741_824L;
    private long maximumAggregateBytes = 2_147_483_648L;

    public Path getRoot() {
        return root;
    }

    public void setRoot(Path root) {
        this.root = root;
    }

    public Duration getExtractionTimeout() {
        return extractionTimeout;
    }

    public void setExtractionTimeout(Duration extractionTimeout) {
        this.extractionTimeout = extractionTimeout;
    }

    public Duration getOperationCloseWaitTimeout() {
        return operationCloseWaitTimeout;
    }

    public void setOperationCloseWaitTimeout(Duration operationCloseWaitTimeout) {
        this.operationCloseWaitTimeout = operationCloseWaitTimeout;
    }

    public int getMaximumPathDepth() {
        return maximumPathDepth;
    }

    public void setMaximumPathDepth(int maximumPathDepth) {
        this.maximumPathDepth = maximumPathDepth;
    }

    public int getMaximumComponentBytes() {
        return maximumComponentBytes;
    }

    public void setMaximumComponentBytes(int maximumComponentBytes) {
        this.maximumComponentBytes = maximumComponentBytes;
    }

    public int getMaximumRelativePathBytes() {
        return maximumRelativePathBytes;
    }

    public void setMaximumRelativePathBytes(int maximumRelativePathBytes) {
        this.maximumRelativePathBytes = maximumRelativePathBytes;
    }

    public int getMaximumConcurrentMaterializations() {
        return maximumConcurrentMaterializations;
    }

    public void setMaximumConcurrentMaterializations(int maximumConcurrentMaterializations) {
        this.maximumConcurrentMaterializations = maximumConcurrentMaterializations;
    }

    public long getMaximumRunBytes() {
        return maximumRunBytes;
    }

    public void setMaximumRunBytes(long maximumRunBytes) {
        this.maximumRunBytes = maximumRunBytes;
    }

    public long getMaximumAggregateBytes() {
        return maximumAggregateBytes;
    }

    public void setMaximumAggregateBytes(long maximumAggregateBytes) {
        this.maximumAggregateBytes = maximumAggregateBytes;
    }
}
