package com.aisre.copilot.diagnosis;

import com.aisre.copilot.diagnosis.Diagnosis.Hypothesis;
import com.aisre.copilot.diagnosis.Diagnosis.Investigation;
import com.aisre.copilot.diagnosis.Diagnosis.Verdict;
import com.aisre.copilot.diagnosis.Diagnosis.Verification;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Combines investigator and verifier output into the final ranking.
 * <ul>
 *   <li>Cited ids that do not exist are dropped and the hypothesis' confidence is halved.</li>
 *   <li>Verifier supported: its adjusted confidence is used. Not supported: half of it. No verdict: 0.75 x own.</li>
 * </ul>
 */
public final class Ranker {

    /** A hypothesis after validation; {@code hypothesis.confidence()} is the final confidence. */
    public record RankedHypothesis(Hypothesis hypothesis, double investigatorConfidence, Verdict verdict,
                                   List<String> droppedSourceIds) {}

    static final int MAX_HYPOTHESES = 3;

    private Ranker() {}

    public static List<RankedHypothesis> rank(Investigation investigation, Verification verification, Set<String> knownIds) {
        List<Hypothesis> hypotheses = investigation.hypotheses() == null ? List.of() : investigation.hypotheses();
        List<RankedHypothesis> ranked = new ArrayList<>();
        for (int i = 0; i < hypotheses.size(); i++) {
            Hypothesis h = hypotheses.get(i);
            if (h == null || h.rootCause() == null || h.rootCause().isBlank()) {
                continue;
            }
            double own = clamp(h.confidence());
            List<String> cited = h.sourceIds() == null ? List.of() : h.sourceIds();
            List<String> known = cited.stream().map(Ranker::normalizeId).filter(knownIds::contains).distinct().toList();
            List<String> dropped = cited.stream().map(Ranker::normalizeId).filter(id -> !knownIds.contains(id)).distinct().toList();
            double confidence = dropped.isEmpty() ? own : own / 2;

            Verdict verdict = verdictFor(verification, i);
            if (verdict == null) {
                confidence *= 0.75;
            } else {
                double checked = clamp(verdict.adjustedConfidence());
                confidence = verdict.supported() ? Math.min(checked, dropped.isEmpty() ? 1 : own / 2) : checked / 2;
            }
            ranked.add(new RankedHypothesis(withConfidence(h, confidence, known), own, verdict, dropped));
        }
        ranked.sort(Comparator.comparingDouble((RankedHypothesis r) -> r.hypothesis().confidence()).reversed());
        return ranked.size() > MAX_HYPOTHESES ? List.copyOf(ranked.subList(0, MAX_HYPOTHESES)) : ranked;
    }

    private static Verdict verdictFor(Verification verification, int index) {
        if (verification == null || verification.verdicts() == null) {
            return null;
        }
        return verification.verdicts().stream().filter(v -> v != null && v.index() == index).findFirst().orElse(null);
    }

    /** Accepts "[LOG1]", "source:LOG1" or "log1". */
    static String normalizeId(String id) {
        if (id == null) {
            return "";
        }
        return id.replaceAll("[\\[\\]\\s]", "").replaceFirst("(?i)^source:", "").toUpperCase();
    }

    private static Hypothesis withConfidence(Hypothesis h, double confidence, List<String> sourceIds) {
        return new Hypothesis(h.rootCause(), h.service(), nullSafe(h.evidenceFor()), nullSafe(h.evidenceAgainst()),
                Math.round(confidence * 100) / 100.0, h.mitigateNow(), h.fixProperly(), sourceIds);
    }

    private static List<String> nullSafe(List<String> list) {
        return list == null ? List.of() : list;
    }

    private static double clamp(double v) {
        return Double.isNaN(v) ? 0 : Math.max(0, Math.min(1, v));
    }
}
