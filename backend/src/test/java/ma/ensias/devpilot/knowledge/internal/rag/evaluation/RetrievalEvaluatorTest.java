package ma.ensias.devpilot.knowledge.internal.rag.evaluation;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RetrievalEvaluatorTest {

    @Test
    void precisionDenominatorRemainsKWhenFewerResultsAreReturned() {
        UUID relevant = UUID.randomUUID();
        UUID missingRelevant = UUID.randomUUID();

        RetrievalMetrics metrics = new RetrievalEvaluator().evaluate(
                List.of(relevant),
                Set.of(relevant, missingRelevant),
                4
        );

        assertThat(metrics.precisionAtK()).isEqualTo(0.25);
        assertThat(metrics.recallAtK()).isEqualTo(0.5);
        assertThat(metrics.meanReciprocalRank()).isEqualTo(1.0);
    }

    @Test
    void computesReciprocalRankFromFirstRelevantPosition() {
        UUID relevant = UUID.randomUUID();
        RetrievalMetrics metrics = new RetrievalEvaluator().evaluate(
                List.of(UUID.randomUUID(), relevant),
                Set.of(relevant),
                5
        );

        assertThat(metrics.precisionAtK()).isEqualTo(0.2);
        assertThat(metrics.recallAtK()).isEqualTo(1.0);
        assertThat(metrics.meanReciprocalRank()).isEqualTo(0.5);
    }

    @Test
    void rejectsInvalidK() {
        assertThatThrownBy(() -> new RetrievalEvaluator().evaluate(
                List.of(), Set.of(), 0
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void averagesMetricsAcrossGoldenSetCases() {
        UUID relevant = UUID.randomUUID();
        RetrievalMetrics metrics = new RetrievalEvaluator().evaluateAll(
                List.of(
                        new RetrievalEvaluationCase(
                                List.of(relevant),
                                Set.of(relevant)
                        ),
                        new RetrievalEvaluationCase(
                                List.of(UUID.randomUUID()),
                                Set.of(relevant)
                        )
                ),
                2
        );

        assertThat(metrics.precisionAtK()).isEqualTo(0.25);
        assertThat(metrics.recallAtK()).isEqualTo(0.5);
        assertThat(metrics.meanReciprocalRank()).isEqualTo(0.5);
    }
}
