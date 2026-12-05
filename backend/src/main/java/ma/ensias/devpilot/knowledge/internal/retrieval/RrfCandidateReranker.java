package ma.ensias.devpilot.knowledge.internal.retrieval;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

@Component
public class RrfCandidateReranker implements CandidateReranker {

    @Override
    public List<RetrievalCandidate> rerank(
            List<RetrievalCandidate> candidates
    ) {
        Objects.requireNonNull(candidates, "candidates are required");
        return candidates.stream()
                .map(candidate -> Objects.requireNonNull(candidate)
                        .withRerankScore(candidate.fusedScore()))
                .toList();
    }
}
