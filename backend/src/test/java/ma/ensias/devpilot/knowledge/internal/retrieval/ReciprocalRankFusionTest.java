package ma.ensias.devpilot.knowledge.internal.retrieval;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReciprocalRankFusionTest {

    private final ReciprocalRankFusion fusion = new ReciprocalRankFusion(10);

    @Test
    void mergesByChunkIdPreservesRanksScoresAndSortsDeterministically() {
        RetrievalCandidate shared = candidate(1, 0.9, null);
        RetrievalCandidate vectorOnly = candidate(2, 0.8, null);
        RetrievalCandidate lexicalShared = candidate(1, null, 0.7);
        RetrievalCandidate lexicalOnly = candidate(3, null, 0.6);

        List<RetrievalCandidate> result = fusion.fuse(
                List.of(shared, vectorOnly),
                List.of(lexicalShared, lexicalOnly)
        );

        assertThat(result).hasSize(3);
        RetrievalCandidate first = result.getFirst();
        assertThat(first.chunkId()).isEqualTo(id(1));
        assertThat(first.vectorScore()).isEqualTo(0.9);
        assertThat(first.lexicalScore()).isEqualTo(0.7);
        assertThat(first.vectorRank()).isEqualTo(1);
        assertThat(first.lexicalRank()).isEqualTo(1);
        assertThat(first.matchedBy()).containsExactlyInAnyOrder(
                "VECTOR", "LEXICAL"
        );
        assertThat(first.fusedScore()).isEqualTo(2.0 / 11);
        assertThat(result).extracting(RetrievalCandidate::chunkId)
                .containsExactly(id(1), id(2), id(3));
    }

    @Test
    void duplicateIdsWithinOneRetrieverAreOnlyCountedOnce() {
        List<RetrievalCandidate> result = fusion.fuse(
                List.of(candidate(4, 1.0, null), candidate(4, 0.5, null)),
                List.of()
        );

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().vectorRank()).isEqualTo(1);
        assertThat(result.getFirst().fusedScore()).isEqualTo(1.0 / 11);
    }

    @Test
    void rejectsNonPositiveK() {
        assertThatThrownBy(() -> new ReciprocalRankFusion(0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    static RetrievalCandidate candidate(
            int id,
            Double vectorScore,
            Double lexicalScore
    ) {
        return new RetrievalCandidate(
                id(id),
                UUID.fromString("00000000-0000-0000-0000-000000000100"),
                id,
                "chunk " + id,
                "title",
                "https://example.test/" + id,
                "JAVA",
                "en",
                vectorScore,
                lexicalScore,
                null,
                null,
                0,
                null,
                Set.of()
        );
    }

    static UUID id(int value) {
        return UUID.fromString(
                "00000000-0000-0000-0000-"
                        + String.format("%012d", value)
        );
    }
}
