package ma.ensias.devpilot.knowledge.internal.retrieval;

public record KnowledgeSearchRequest(
        String query,
        Integer limit,
        String technology
) {
}
