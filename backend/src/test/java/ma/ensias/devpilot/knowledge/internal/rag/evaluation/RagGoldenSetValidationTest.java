package ma.ensias.devpilot.knowledge.internal.rag.evaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RagGoldenSetValidationTest {

    @Test
    void goldenSetHasRequiredFieldsAndContainsNoSecretPatterns()
            throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        try (var stream = getClass().getResourceAsStream(
                "/rag/golden-set.jsonl"
        )) {
            assertThat(stream).isNotNull();
            List<String> cases = new BufferedReader(new InputStreamReader(
                    stream,
                    StandardCharsets.UTF_8
            )).lines().toList();

            assertThat(cases).hasSizeGreaterThanOrEqualTo(3);
            for (String line : cases) {
                JsonNode value = mapper.readTree(line);
                assertThat(value.hasNonNull("id")).isTrue();
                assertThat(value.hasNonNull("question")).isTrue();
                assertThat(value.get("expectedRelevantChunkIds").isArray())
                        .isTrue();
                assertThat(value.get("factsRequired").isArray()).isTrue();
                assertThat(value.get("abstentionExpected").isBoolean())
                        .isTrue();
                assertThat(value.hasNonNull("technology")).isTrue();
                assertThat(value.hasNonNull("language")).isTrue();
                assertThat(line)
                        .doesNotContain("ghp_", "github_pat_", "AKIA");
            }
        }
    }
}
