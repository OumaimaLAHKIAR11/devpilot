package ma.ensias.devpilot.knowledge.internal.retrieval;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Component
public class ReciprocalRankFusion {

    private final int k;

    public ReciprocalRankFusion(
            @Value("${devpilot.knowledge.retrieval.rrf-k:60}") int k
    ) {
        if (k <= 0) {
            throw new IllegalArgumentException("RRF k must be positive");
        }
        this.k = k;
    }

    public int k() {
        return k;
    }

    public List<RetrievalCandidate> fuse(
            List<RetrievalCandidate> vectorCandidates,
            List<RetrievalCandidate> lexicalCandidates
    ) {
        Objects.requireNonNull(vectorCandidates);
        Objects.requireNonNull(lexicalCandidates);

        Map<java.util.UUID, CandidateState> states = new LinkedHashMap<>();
        addRankedList(states, vectorCandidates, true);
        addRankedList(states, lexicalCandidates, false);

        List<RetrievalCandidate> fused = new ArrayList<>(states.size());
        for (CandidateState state : states.values()) {
            fused.add(state.toCandidate());
        }
        fused.sort(
                Comparator.comparingDouble(RetrievalCandidate::fusedScore)
                        .reversed()
                        .thenComparing(RetrievalCandidate::chunkId)
        );
        return List.copyOf(fused);
    }

    private void addRankedList(
            Map<java.util.UUID, CandidateState> states,
            List<RetrievalCandidate> candidates,
            boolean vector
    ) {
        Map<java.util.UUID, Integer> seenRanks = new HashMap<>();
        for (int index = 0; index < candidates.size(); index++) {
            RetrievalCandidate candidate = Objects.requireNonNull(
                    candidates.get(index),
                    "Candidates must not be null"
            );
            int rank = index + 1;
            if (seenRanks.putIfAbsent(candidate.chunkId(), rank) != null) {
                continue;
            }
            CandidateState state = states.computeIfAbsent(
                    candidate.chunkId(),
                    ignored -> new CandidateState(candidate)
            );
            state.add(candidate, rank, vector, k);
        }
    }

    private static final class CandidateState {

        private final RetrievalCandidate metadata;
        private Double vectorScore;
        private Double lexicalScore;
        private Integer vectorRank;
        private Integer lexicalRank;
        private double fusedScore;
        private final Set<String> matchedBy = new LinkedHashSet<>();

        private CandidateState(RetrievalCandidate metadata) {
            this.metadata = metadata;
        }

        private void add(
                RetrievalCandidate candidate,
                int rank,
                boolean vector,
                int k
        ) {
            if (vector) {
                vectorScore = candidate.vectorScore();
                vectorRank = rank;
                matchedBy.add("VECTOR");
            } else {
                lexicalScore = candidate.lexicalScore();
                lexicalRank = rank;
                matchedBy.add("LEXICAL");
            }
            fusedScore += 1.0 / ((double) k + rank);
        }

        private RetrievalCandidate toCandidate() {
            return metadata.withFusion(
                    vectorScore,
                    lexicalScore,
                    vectorRank,
                    lexicalRank,
                    fusedScore,
                    matchedBy
            );
        }
    }
}
