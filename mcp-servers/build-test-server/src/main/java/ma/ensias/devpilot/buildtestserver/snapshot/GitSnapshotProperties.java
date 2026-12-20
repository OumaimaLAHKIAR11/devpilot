package ma.ensias.devpilot.buildtestserver.snapshot;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "devpilot.git-snapshot")
public class GitSnapshotProperties {

    private URI baseUrl = URI.create("http://localhost:8083");
    private String apiKey = "";
    private Duration connectionTimeout = Duration.ofSeconds(5);
    private Duration transferTimeout = Duration.ofMinutes(2);
    private long maximumMultipartBytes = 536_870_912L;
    private int maximumManifestBytes = 4_194_304;
    private long maximumZipBytes = 524_288_000L;
    private Path temporaryDirectory = Path.of(System.getProperty("java.io.tmpdir"));

    public URI getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(URI baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public Duration getConnectionTimeout() {
        return connectionTimeout;
    }

    public void setConnectionTimeout(Duration connectionTimeout) {
        this.connectionTimeout = connectionTimeout;
    }

    public Duration getTransferTimeout() {
        return transferTimeout;
    }

    public void setTransferTimeout(Duration transferTimeout) {
        this.transferTimeout = transferTimeout;
    }

    public long getMaximumMultipartBytes() {
        return maximumMultipartBytes;
    }

    public void setMaximumMultipartBytes(long maximumMultipartBytes) {
        this.maximumMultipartBytes = maximumMultipartBytes;
    }

    public int getMaximumManifestBytes() {
        return maximumManifestBytes;
    }

    public void setMaximumManifestBytes(int maximumManifestBytes) {
        this.maximumManifestBytes = maximumManifestBytes;
    }

    public long getMaximumZipBytes() {
        return maximumZipBytes;
    }

    public void setMaximumZipBytes(long maximumZipBytes) {
        this.maximumZipBytes = maximumZipBytes;
    }

    public Path getTemporaryDirectory() {
        return temporaryDirectory;
    }

    public void setTemporaryDirectory(Path temporaryDirectory) {
        this.temporaryDirectory = temporaryDirectory;
    }
}
