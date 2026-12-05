package ma.ensias.devpilot.knowledge.internal.rag;

public record RagQuestion(
        String question,
        String technology,
        String language
) {
    public RagQuestion {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("question must not be blank");
        }
        if (question.length() > 8000) {
            throw new IllegalArgumentException(
                    "question must not exceed 8000 characters"
            );
        }
        technology = normalizeOptional(technology, 30, "technology");
        language = normalizeOptional(language, 10, "language");
    }

    private static String normalizeOptional(
            String value,
            int maxLength,
            String name
    ) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.strip();
        if (normalized.length() > maxLength) {
            throw new IllegalArgumentException(
                    name + " must not exceed " + maxLength + " characters"
            );
        }
        return normalized;
    }
}
