package ma.ensias.devpilot.knowledge.internal.retrieval;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Component
public class KnowledgeContextBuilder {

    private static final String RETRIEVAL_VERSION = "hybrid-rrf-v1";

    private final int maxCharacters;

    public KnowledgeContextBuilder(
            @Value("${devpilot.knowledge.retrieval.context-max-characters:24000}")
            int maxCharacters
    ) {
        if (maxCharacters <= 0) {
            throw new IllegalArgumentException(
                    "Context character budget must be positive"
            );
        }
        this.maxCharacters = maxCharacters;
    }

    public KnowledgeContext build(
            String query,
            List<RetrievalCandidate> candidates
    ) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("query must not be blank");
        }
        Objects.requireNonNull(candidates, "candidates are required");

        int usedCharacters = query.length();
        List<ContextPassage> passages = new ArrayList<>();
        Set<UUID> seenChunks = new HashSet<>();

        for (RetrievalCandidate candidate : candidates) {
            Objects.requireNonNull(candidate, "candidate must not be null");
            if (!seenChunks.add(candidate.chunkId())) {
                continue;
            }
            int passageCharacters = passageCharacters(candidate);
            if ((long) usedCharacters + passageCharacters > maxCharacters) {
                throw new ContextBudgetExceededException();
            }

            int index = passages.size() + 1;
            passages.add(new ContextPassage(
                    "S" + index,
                    candidate.chunkId(),
                    candidate.documentId(),
                    candidate.title(),
                    candidate.sourceUri(),
                    candidate.content(),
                    candidate.technology(),
                    candidate.language(),
                    candidate.rerankScore() != null
                            ? candidate.rerankScore()
                            : candidate.fusedScore()
            ));
            usedCharacters += passageCharacters;
        }

        return new KnowledgeContext(
                UUID.randomUUID(),
                query,
                passages,
                Instant.now(),
                RETRIEVAL_VERSION
        );
    }

    private int passageCharacters(RetrievalCandidate candidate) {
        return length(candidate.title())
                + length(candidate.sourceUri())
                + length(candidate.technology())
                + length(candidate.language())
                + candidate.content().length()
                + 16;
    }

    private int length(String value) {
        return value == null ? 0 : value.length();
    }
}
