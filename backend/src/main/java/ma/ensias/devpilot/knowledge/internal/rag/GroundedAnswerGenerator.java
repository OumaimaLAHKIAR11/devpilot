package ma.ensias.devpilot.knowledge.internal.rag;

public interface GroundedAnswerGenerator {

    GeneratedAnswer generate(GroundedPrompt prompt);

    String modelId();
}
