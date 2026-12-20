package ma.ensias.devpilot.buildtestserver.snapshot;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(GitSnapshotProperties.class)
public class SnapshotClientConfiguration {
}
