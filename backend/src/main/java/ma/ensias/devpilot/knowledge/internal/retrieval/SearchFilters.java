package ma.ensias.devpilot.knowledge.internal.retrieval;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

public record SearchFilters(
        List<String> technologies,
        List<String> languages,
        boolean activeOnly,
        boolean indexedOnly
) {
    public SearchFilters {
        technologies = immutableValues(technologies);
        languages = immutableValues(languages);
    }

    public static SearchFilters defaults() {
        return new SearchFilters(List.of(), List.of(), true, true);
    }

    private static List<String> immutableValues(List<String> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }

        List<String> normalized = new ArrayList<>(values.size());
        for (String value : values) {
            Objects.requireNonNull(value, "Filter values must not be null");
            if (value.isBlank()) {
                throw new IllegalArgumentException(
                        "Filter values must not be blank"
                );
            }
            normalized.add(value);
        }
        return List.copyOf(new LinkedHashSet<>(normalized));
    }
}
