package ma.ensias.devpilot.knowledge.internal.retrieval;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RetrievalContractTest {

    @Test
    void defaultsFiltersToActiveIndexedAndCopiesValues() {
        SearchFilters defaults = SearchFilters.defaults();
        assertThat(defaults.activeOnly()).isTrue();
        assertThat(defaults.indexedOnly()).isTrue();

        List<String> technologies = new ArrayList<>(List.of("JAVA"));
        SearchFilters filters = new SearchFilters(
                technologies, List.of("en"), true, true
        );
        technologies.add("MAVEN");

        assertThat(filters.technologies()).containsExactly("JAVA");
        assertThatThrownBy(() -> filters.technologies().add("MAVEN"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void requestValidatesLimitsAndDefaultsNullFilters() {
        RetrievalRequest request = new RetrievalRequest("query", 10, 5, null);
        assertThat(request.filters().activeOnly()).isTrue();
        assertThat(request.filters().indexedOnly()).isTrue();

        assertThatThrownBy(() -> new RetrievalRequest("", 10, 5, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetrievalRequest("query", 201, 5, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetrievalRequest("query", 10, 51, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetrievalRequest("query", 5, 6, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
