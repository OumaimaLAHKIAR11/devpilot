package ma.ensias.devpilot.knowledge.internal.ingestion;

import java.util.Objects;

public record IngestionCommand(
        String filename,
        byte[] content,
        String title,
        String sourceUri,
        String sourceVersion,
        String technology,
        String language
) {
    public IngestionCommand {
        if (filename == null || filename.isBlank()) {
            throw new IllegalArgumentException("filename is required");
        }

        Objects.requireNonNull(content, "content is required");
        content = content.clone();

        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("title is required");
        }

        if (technology == null || technology.isBlank()) {
            throw new IllegalArgumentException("technology is required");
        }
    }

    @Override
    public byte[] content() {
        return content.clone();
    }
}