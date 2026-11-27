package com.aisre.copilot.context;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Everything the copilot knows about one incident, already redacted. Stored as JSON on the incident and rendered
 * into the prompts. Every piece of evidence has a short id (LOG1, CH1, MET1) that hypotheses must cite.
 */
public record ContextPack(
        String service,
        String alertname,
        String severity,
        String summary,
        Instant startsAt,
        Instant windowFrom,
        Instant windowTo,
        List<String> dependencies,
        List<LogEvidence> logs,
        List<MetricEvidence> metrics,
        List<ChangeEvidence> changes,
        List<String> gaps) {

    public record LogEvidence(String id, String service, String signature, int count, Instant firstSeen,
                              Instant lastSeen, String sample) {}

    /** {@code baseline} is the median before the incident; null values mean no data. */
    public record MetricEvidence(String id, String service, String name, Double baseline, Double peak,
                                 Double latest) {}

    /** {@code supersededBy} is the id of a later change to the same service (e.g. a rollback), or null. */
    public record ChangeEvidence(String id, String changeId, String service, String type, String description,
                                 Instant ts, String supersededBy) {}

    /** Errors whose last occurrence is this long before the alert belong to an earlier, finished problem. */
    static final java.time.Duration STOPPED_BEFORE_ALERT = java.time.Duration.ofMinutes(2);

    /** Id under which the alert itself can be cited. */
    public static final String ALERT_ID = "ALERT";

    public Set<String> evidenceIds() {
        Set<String> ids = new LinkedHashSet<>();
        ids.add(ALERT_ID);
        logs.forEach(l -> ids.add(l.id()));
        metrics.forEach(m -> ids.add(m.id()));
        changes.forEach(c -> ids.add(c.id()));
        return ids;
    }

    /** Short text used to retrieve runbooks and past incidents. */
    public String retrievalQuery() {
        StringBuilder sb = new StringBuilder(alertname).append(" on ").append(service);
        if (summary != null) {
            sb.append(": ").append(summary);
        }
        logs.stream().limit(3).forEach(l -> sb.append("\n").append(l.signature()));
        changes.stream().limit(2).forEach(c -> sb.append("\nrecent ").append(c.type()).append(": ").append(c.description()));
        return sb.toString();
    }

    /** The evidence section of the prompts. Kept compact (~2,000 tokens at most). */
    public String render() {
        StringBuilder sb = new StringBuilder();
        sb.append("[").append(ALERT_ID).append("] ").append(alertname).append(" on ").append(service)
                .append(severity != null ? " (severity " + severity + ")" : "")
                .append(", firing since ").append(startsAt).append('\n');
        if (summary != null) {
            sb.append("Alert summary: ").append(summary).append('\n');
        }
        sb.append("Evidence window: ").append(windowFrom).append(" to ").append(windowTo).append('\n');
        sb.append("Dependencies of ").append(service).append(": ")
                .append(dependencies.isEmpty() ? "unknown / none" : String.join(", ", dependencies)).append("\n\n");

        sb.append("RECENT CHANGES (service and its dependencies, from 30 min before the alert):\n");
        if (changes.isEmpty()) {
            sb.append("- none recorded\n");
        }
        for (ChangeEvidence c : changes) {
            long minutes = Duration.between(c.ts(), startsAt).toMinutes();
            sb.append("- [").append(c.id()).append("] ").append(c.ts()).append(' ').append(c.service()).append(' ')
                    .append(c.type()).append(": ").append(c.description())
                    .append(minutes >= 0 ? " (" + minutes + " min before the alert)" : " (after the alert started)");
            if (c.supersededBy() != null) {
                sb.append(" -- SUPERSEDED by [").append(c.supersededBy()).append("], no longer running");
            }
            sb.append('\n');
        }

        sb.append("\nMETRICS (baseline = median before the incident; peak and latest in the window):\n");
        if (metrics.isEmpty()) {
            sb.append("- none available\n");
        }
        for (MetricEvidence m : metrics) {
            sb.append("- [").append(m.id()).append("] ").append(m.service()).append(' ').append(m.name())
                    .append(": baseline ").append(fmt(m.baseline())).append(", peak ").append(fmt(m.peak()))
                    .append(", latest ").append(fmt(m.latest())).append('\n');
        }

        sb.append("\nERROR LOG SIGNATURES (grouped, most frequent first, personal data redacted):\n");
        if (logs.isEmpty()) {
            sb.append("- none found\n");
        }
        for (LogEvidence l : logs) {
            sb.append("- [").append(l.id()).append("] ").append(l.service()).append(" x").append(l.count())
                    .append(", first seen ").append(l.firstSeen()).append(", last seen ").append(l.lastSeen());
            if (l.lastSeen() != null && l.lastSeen().isBefore(startsAt.minus(STOPPED_BEFORE_ALERT))) {
                long ago = java.time.Duration.between(l.lastSeen(), startsAt).toMinutes();
                sb.append(" -- STOPPED ").append(ago).append(" min before this alert started (earlier problem)");
            }
            sb.append('\n')
                    .append("  ").append(l.sample().replace("\n", "\n  ")).append('\n');
        }
        if (!gaps.isEmpty()) {
            sb.append("\nDATA GAPS (could not be collected):\n");
            gaps.forEach(g -> sb.append("- ").append(g).append('\n'));
        }
        return sb.toString();
    }

    private static String fmt(Double v) {
        if (v == null) {
            return "n/a";
        }
        return Math.abs(v) >= 100 ? String.format(Locale.ROOT, "%.0f", v) : String.format(Locale.ROOT, "%.3f", v);
    }
}
