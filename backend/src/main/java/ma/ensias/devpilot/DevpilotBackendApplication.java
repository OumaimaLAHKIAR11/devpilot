package ma.ensias.devpilot;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import ma.ensias.devpilot.knowledge.internal.chunking.ChunkingProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(ChunkingProperties.class)
public class DevpilotBackendApplication {

	public static void main(String[] args) {
		SpringApplication.run(DevpilotBackendApplication.class, args);
	}

}
