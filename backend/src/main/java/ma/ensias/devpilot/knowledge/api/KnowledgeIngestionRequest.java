package ma.ensias.devpilot.knowledge.api;

public record KnowledgeIngestionRequest(
        String title,
        String sourceUri,
        String sourceVersion,
        String technology,
        String language
) {
}