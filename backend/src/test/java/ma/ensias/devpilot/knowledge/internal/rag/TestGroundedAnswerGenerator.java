package ma.ensias.devpilot.knowledge.internal.rag;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@Profile("test")
public class TestGroundedAnswerGenerator implements GroundedAnswerGenerator {

    @Override
    public GeneratedAnswer generate(GroundedPrompt prompt) {
        return new GeneratedAnswer("", List.of(), true);
    }

    @Override
    public String modelId() {
        return "deterministic-test-generator";
    }
}
