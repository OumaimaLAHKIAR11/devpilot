package ma.ensias.devpilot.knowledge.internal.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SpringAiGroundedAnswerGeneratorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void parsesStrictGroundedAnswerJson() {
        GeneratedAnswer answer = SpringAiGroundedAnswerGenerator.parseResponse(
                """
                        {"answerText":"Documented [S1]",
                         "citedSourceIds":["S1"],
                         "insufficientEvidence":false}
                        """,
                objectMapper
        );

        assertThat(answer).isEqualTo(new GeneratedAnswer(
                "Documented [S1]",
                List.of("S1"),
                false
        ));
    }

    @Test
    void rejectsEmptyMalformedAndTrailingModelResponses() {
        for (String response : List.of(
                "",
                "not json",
                "{\"answerText\":\"answer\"}",
                """
                        {"answerText":"answer","citedSourceIds":[],
                         "insufficientEvidence":false} trailing
                        """
        )) {
            assertThatThrownBy(() ->
                    SpringAiGroundedAnswerGenerator.parseResponse(
                            response,
                            objectMapper
                    )
            ).isInstanceOf(InvalidGeneratedAnswerException.class);
        }
    }

    @Test
    void rejectsOversizedModelResponses() {
        assertThatThrownBy(() ->
                SpringAiGroundedAnswerGenerator.parseResponse(
                        "x".repeat(20_001),
                        objectMapper
                )
        ).isInstanceOf(InvalidGeneratedAnswerException.class);
    }
}
