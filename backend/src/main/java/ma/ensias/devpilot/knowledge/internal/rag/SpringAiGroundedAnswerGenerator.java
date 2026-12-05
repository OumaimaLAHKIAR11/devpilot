package ma.ensias.devpilot.knowledge.internal.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Component
@Profile("!test")
public class SpringAiGroundedAnswerGenerator
        implements GroundedAnswerGenerator {

    private static final int MAX_GENERATION_RESPONSE_CHARACTERS = 20_000;

    private final ChatClient chatClient;
    private final ObjectMapper objectMapper;
    private final String modelId;

    public SpringAiGroundedAnswerGenerator(
            ChatClient.Builder chatClientBuilder,
            ObjectMapper objectMapper,
            @Value("${spring.ai.openai.chat.options.model}") String modelId
    ) {
        this.chatClient = Objects.requireNonNull(chatClientBuilder).build();
        this.objectMapper = Objects.requireNonNull(objectMapper);
        if (modelId == null || modelId.isBlank()) {
            throw new IllegalArgumentException(
                    "Configured chat model is required"
            );
        }
        this.modelId = modelId;
    }

    @Override
    public GeneratedAnswer generate(GroundedPrompt prompt) {
        Objects.requireNonNull(prompt, "prompt is required");

        String response;
        try {
            response = chatClient.prompt()
                    .system(prompt.systemPrompt())
                    .user(prompt.userPrompt())
                    .call()
                    .content();
        } catch (RuntimeException exception) {
            throw new GroundedGenerationException(exception);
        }
        return parseResponse(response, objectMapper);
    }

    @Override
    public String modelId() {
        return modelId;
    }

    static GeneratedAnswer parseResponse(
            String response,
            ObjectMapper objectMapper
    ) {
        try {
            if (response == null
                    || response.length() > MAX_GENERATION_RESPONSE_CHARACTERS) {
                throw new IllegalArgumentException(
                        "Model response exceeds the output limit"
                );
            }
            JsonNode root = objectMapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(response);
            if (root == null
                    || !root.isObject()
                    || root.size() != 3
                    || !root.has("answerText")
                    || !root.get("answerText").isTextual()
                    || !root.has("citedSourceIds")
                    || !root.get("citedSourceIds").isArray()
                    || !root.has("insufficientEvidence")
                    || !root.get("insufficientEvidence").isBoolean()) {
                throw new IllegalArgumentException(
                        "Model returned an invalid answer format"
                );
            }

            List<String> citations = new ArrayList<>();
            for (JsonNode citation : root.get("citedSourceIds")) {
                if (!citation.isTextual()) {
                    throw new IllegalArgumentException(
                            "Model returned an invalid citation format"
                    );
                }
                citations.add(citation.textValue());
            }
            return new GeneratedAnswer(
                    root.get("answerText").textValue(),
                    citations,
                    root.get("insufficientEvidence").booleanValue()
            );
        } catch (Exception exception) {
            throw new InvalidGeneratedAnswerException(exception);
        }
    }
}
