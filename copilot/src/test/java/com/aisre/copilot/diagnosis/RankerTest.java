package com.aisre.copilot.diagnosis;

import com.aisre.copilot.diagnosis.Diagnosis.Hypothesis;
import com.aisre.copilot.diagnosis.Diagnosis.Investigation;
import com.aisre.copilot.diagnosis.Diagnosis.Verdict;
import com.aisre.copilot.diagnosis.Diagnosis.Verification;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class RankerTest {

    private static Hypothesis h(String cause, double confidence, List<String> sources) {
        return new Hypothesis(cause, "svc", List.of("x"), List.of(), confidence, "m", "f", sources);
    }

    private static final Set<String> KNOWN = Set.of("LOG1", "CH1", "RB1");

    @Test
    void unknownSourcesAreDroppedAndConfidenceHalved() {
        var inv = new Investigation("s", List.of(h("a", 0.8, List.of("[LOG1]", "source:rb1", "RB7"))));

        var ranked = Ranker.rank(inv, null, KNOWN);

        assertThat(ranked.getFirst().droppedSourceIds()).containsExactly("RB7");
        assertThat(ranked.getFirst().hypothesis().sourceIds()).containsExactly("LOG1", "RB1");
        assertThat(ranked.getFirst().hypothesis().confidence()).isEqualTo(0.3); // 0.8 / 2 * 0.75 (unverified)
    }

    @Test
    void verifierReordersHypotheses() {
        var inv = new Investigation("s", List.of(h("first", 0.6, List.of("LOG1")), h("second", 0.3, List.of("CH1"))));
        var ver = new Verification(List.of(
                new Verdict(0, false, 0.4, "contradicted by [CH1]"),
                new Verdict(1, true, 0.7, "deploy right before [CH1]")));

        var ranked = Ranker.rank(inv, ver, KNOWN);

        assertThat(ranked).extracting(r -> r.hypothesis().rootCause()).containsExactly("second", "first");
        assertThat(ranked.get(0).hypothesis().confidence()).isEqualTo(0.7);
        assertThat(ranked.get(1).hypothesis().confidence()).isEqualTo(0.2);
    }

    @Test
    void keepsAtMostThreeAndSkipsEmptyOnes() {
        var inv = new Investigation("s", List.of(h("a", 0.4, List.of()), h("", 0.9, List.of()), h("b", 0.3, List.of()),
                h("c", 0.2, List.of()), h("d", 0.1, List.of())));

        assertThat(Ranker.rank(inv, null, KNOWN)).extracting(r -> r.hypothesis().rootCause()).containsExactly("a", "b", "c");
    }
}
