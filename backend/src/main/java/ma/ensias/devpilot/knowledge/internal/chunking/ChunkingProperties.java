package ma.ensias.devpilot.knowledge.internal.chunking;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "devpilot.knowledge.chunking")
public record ChunkingProperties(
        int chunkSize,
        int overlap,
        int minimumChunkSize
) {
    public ChunkingProperties {
        if (chunkSize <= 0) {
            throw new IllegalArgumentException(
                    "chunkSize must be greater than zero"
            );
        }

        if (overlap < 0 || overlap >= chunkSize) {
            throw new IllegalArgumentException(
                    "overlap must be >= 0 and < chunkSize"
            );
        }

        if (minimumChunkSize <= 0 || minimumChunkSize > chunkSize) {
            throw new IllegalArgumentException(
                    "minimumChunkSize must be > 0 and <= chunkSize"
            );
        }
    }
}