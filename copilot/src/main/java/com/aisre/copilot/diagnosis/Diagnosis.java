package com.aisre.copilot.diagnosis;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import java.util.List;

/** LLM output shapes (via {@code ChatClient...entity(...)}), as specified in the design doc. */
public final class Diagnosis {

    private Diagnosis() {}

    public record Hypothesis(
            @JsonPropertyDescription("One sentence: the specific root cause, naming the component and the trigger")
            String rootCause,
            @JsonPropertyDescription("Service where the root cause is located")
            String service,
            @JsonPropertyDescription("Concrete facts from the evidence supporting this cause, each citing [ID]")
            List<String> evidenceFor,
            @JsonPropertyDescription("Facts from the evidence that weaken this cause, each citing [ID]; empty if none")
            List<String> evidenceAgainst,
            @JsonPropertyDescription("Probability between 0 and 1 that this is the root cause")
            double confidence,
            @JsonPropertyDescription("Safest action to stop the impact now (e.g. roll back a specific change)")
            String mitigateNow,
            @JsonPropertyDescription("Permanent fix so it does not happen again")
            String fixProperly,
            @JsonPropertyDescription("IDs of every evidence item and source used, e.g. LOG1, CH1, MET2, RB1")
            List<String> sourceIds) {}

    public record Investigation(
            @JsonPropertyDescription("Two or three sentences on what is happening, or 'insufficient evidence'")
            String summary,
            @JsonPropertyDescription("2 or 3 distinct hypotheses, most likely first")
            List<Hypothesis> hypotheses) {}

    public record Verdict(
            @JsonPropertyDescription("Index of the hypothesis in the given list, starting at 0")
            int index,
            @JsonPropertyDescription("True only if the evidence supports it and nothing clearly contradicts it")
            boolean supported,
            @JsonPropertyDescription("Your own probability between 0 and 1 after checking the evidence")
            double adjustedConfidence,
            @JsonPropertyDescription("Short reason citing evidence IDs")
            String reason) {}

    public record Verification(List<Verdict> verdicts) {}
}
