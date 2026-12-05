package ma.ensias.devpilot.knowledge.internal.rag;

import java.util.Objects;

public record GroundedPrompt(
        String systemPrompt,
        String userPrompt,
        String promptVersion
) {
    public GroundedPrompt {
        Objects.requireNonNull(systemPrompt);
        Objects.requireNonNull(userPrompt);
        if (promptVersion == null || promptVersion.isBlank()) {
            throw new IllegalArgumentException("promptVersion is required");
        }
    }
}
