package ma.ensias.devpilot.knowledge.internal.rag;

import ma.ensias.devpilot.knowledge.internal.retrieval.ContextPassage;
import ma.ensias.devpilot.knowledge.internal.retrieval.KnowledgeContext;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class CitationValidator {

    private static final Pattern CITATION_MARKER =
            Pattern.compile("\\[([^\\[\\]]+)]");

    public List<ContextPassage> validate(
            List<String> citationIds,
            KnowledgeContext context
    ) {
        Objects.requireNonNull(citationIds, "citationIds are required");
        Objects.requireNonNull(context, "context is required");

        Map<String, ContextPassage> passages = passagesByCitation(context);
        LinkedHashSet<String> uniqueIds = new LinkedHashSet<>();
        for (String citationId : citationIds) {
            if (citationId == null || !passages.containsKey(citationId)) {
                throw new InvalidCitationException();
            }
            uniqueIds.add(citationId);
        }

        List<ContextPassage> resolved = new ArrayList<>(uniqueIds.size());
        for (String citationId : uniqueIds) {
            resolved.add(passages.get(citationId));
        }
        return List.copyOf(resolved);
    }

    public void validateAnswerMarkers(
            String answerText,
            List<String> citationIds,
            KnowledgeContext context
    ) {
        Objects.requireNonNull(answerText, "answerText is required");
        Map<String, ContextPassage> passages = passagesByCitation(context);
        LinkedHashSet<String> returnedIds = new LinkedHashSet<>(citationIds);
        Matcher matcher = CITATION_MARKER.matcher(answerText);
        LinkedHashSet<String> answerIds = new LinkedHashSet<>();
        while (matcher.find()) {
            String citationId = matcher.group(1);
            if (!passages.containsKey(citationId)
                    || !returnedIds.contains(citationId)) {
                throw new InvalidCitationException();
            }
            answerIds.add(citationId);
        }
        if (answerIds.isEmpty() || !answerIds.equals(returnedIds)) {
            throw new InvalidCitationException();
        }
    }

    private Map<String, ContextPassage> passagesByCitation(
            KnowledgeContext context
    ) {
        Map<String, ContextPassage> passages = new HashMap<>();
        for (ContextPassage passage : context.passages()) {
            if (passages.putIfAbsent(
                    passage.citationId(),
                    passage
            ) != null) {
                throw new IllegalArgumentException(
                        "KnowledgeContext contains duplicate citation IDs"
                );
            }
        }
        return passages;
    }
}
