package ma.ensias.devpilot.gitserver.snapshot;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class SnapshotWebConfiguration implements WebMvcConfigurer {

    private final SnapshotLimits limits;

    public SnapshotWebConfiguration(SnapshotLimits limits) {
        this.limits = limits;
    }

    @Override
    public void configureAsyncSupport(AsyncSupportConfigurer configurer) {
        configurer.setDefaultTimeout(
                limits.maximumExportDuration().toMillis()
        );
    }
}
