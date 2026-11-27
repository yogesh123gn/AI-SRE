package com.aisre.copilot.context;

import com.aisre.copilot.changes.ChangeRepository;
import com.aisre.copilot.config.CopilotProperties;
import com.aisre.copilot.connectors.ChangeEvent;
import com.aisre.copilot.connectors.LogSource;
import com.aisre.copilot.connectors.MetricSource;
import com.aisre.copilot.context.ContextPack.ChangeEvidence;
import com.aisre.copilot.context.ContextPack.LogEvidence;
import com.aisre.copilot.context.ContextPack.MetricEvidence;
import com.aisre.copilot.incident.IncidentRepository.Incident;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Pulls logs, metrics and changes around an alert and turns them into a small, redacted {@link ContextPack}.
 * Any source may be missing or down: what could not be collected is listed as a gap instead of failing.
 */
@Component
public class ContextBuilder {

    static final Duration LOG_LOOKBACK = Duration.ofMinutes(10);
    static final Duration METRIC_LOOKBACK = Duration.ofMinutes(20);
    static final Duration BASELINE_GAP = Duration.ofMinutes(5);
    static final Duration CHANGE_LOOKBACK = Duration.ofMinutes(30);
    static final int LOG_LIMIT = 300;
    static final int TOP_SIGNATURES_SERVICE = 5;
    static final int TOP_SIGNATURES_DEPENDENCY = 3;

    private static final Logger log = LoggerFactory.getLogger(ContextBuilder.class);

    private final LogSource logs;
    private final MetricSource metrics;
    private final ChangeRepository changes;
    private final Redactor redactor;
    private final CopilotProperties props;

    public ContextBuilder(ObjectProvider<LogSource> logs, ObjectProvider<MetricSource> metrics,
                          ChangeRepository changes, Redactor redactor, CopilotProperties props) {
        this.logs = logs.getIfAvailable();
        this.metrics = metrics.getIfAvailable();
        this.changes = changes;
        this.redactor = redactor;
        this.props = props;
    }

    public ContextPack build(Incident incident, String summary) {
        String service = incident.service();
        Instant startsAt = incident.startedAt();
        Instant to = incident.resolvedAt() != null ? incident.resolvedAt() : Instant.now();
        List<String> deps = props.dependenciesOf(service);
        Set<String> scope = new LinkedHashSet<>();
        scope.add(service);
        scope.addAll(deps);
        List<String> gaps = new ArrayList<>();

        List<LogEvidence> logEvidence = new ArrayList<>();
        if (logs == null) {
            gaps.add("no log source configured");
        } else {
            for (String s : scope) {
                try {
                    var lines = logs.fetch(s, startsAt.minus(LOG_LOOKBACK), to, LOG_LIMIT);
                    int top = s.equals(service) ? TOP_SIGNATURES_SERVICE : TOP_SIGNATURES_DEPENDENCY;
                    for (Fingerprinter.Signature sig : Fingerprinter.fingerprint(lines, top)) {
                        logEvidence.add(new LogEvidence("LOG" + (logEvidence.size() + 1), s,
                                redactor.redact(sig.signature()), sig.count(), sig.firstSeen(), sig.lastSeen(),
                                redactor.redact(sig.sample())));
                    }
                } catch (RuntimeException e) {
                    log.warn("logs for {} unavailable: {}", s, e.toString());
                    gaps.add("logs for " + s + " (" + logs.type() + " unreachable or failed)");
                }
            }
        }

        List<MetricEvidence> metricEvidence = new ArrayList<>();
        if (metrics == null) {
            gaps.add("no metric source configured");
        } else {
            for (String s : scope) {
                try {
                    for (MetricSource.Series series : metrics.fetch(s, startsAt.minus(METRIC_LOOKBACK), to)) {
                        if (series.points().isEmpty()) {
                            continue; // e.g. a dependency such as postgres that the queries do not cover
                        }
                        metricEvidence.add(summarize("MET" + (metricEvidence.size() + 1), series, startsAt));
                    }
                } catch (RuntimeException e) {
                    log.warn("metrics for {} unavailable: {}", s, e.toString());
                    gaps.add("metrics for " + s + " (" + metrics.type() + " unreachable or failed)");
                }
            }
        }

        List<ChangeEvidence> changeEvidence = changeEvidence(changes.recent(scope, startsAt.minus(CHANGE_LOOKBACK), to), redactor);

        return new ContextPack(service, incident.alertname(), incident.severity(), redactor.redact(summary), startsAt,
                startsAt.minus(LOG_LOOKBACK), to, deps, logEvidence, metricEvidence, changeEvidence, gaps);
    }

    /**
     * Newest first. A change is superseded when a later change of the same type hit the same service before the
     * evidence window ended (typically a rollback): it is no longer what is running.
     */
    static List<ChangeEvidence> changeEvidence(List<ChangeEvent> recent, Redactor redactor) {
        List<ChangeEvidence> result = new ArrayList<>();
        for (int i = 0; i < recent.size(); i++) {
            ChangeEvent c = recent.get(i);
            String supersededBy = null;
            for (int j = i - 1; j >= 0; j--) { // newer changes come first
                ChangeEvent later = recent.get(j);
                if (later.service().equals(c.service()) && later.type().equals(c.type()) && later.ts().isAfter(c.ts())) {
                    supersededBy = "CH" + (j + 1);
                    break;
                }
            }
            result.add(new ChangeEvidence("CH" + (i + 1), c.id(), c.service(), c.type(), redactor.redact(c.description()),
                    c.ts(), supersededBy));
        }
        return result;
    }

    static MetricEvidence summarize(String id, MetricSource.Series series, Instant startsAt) {
        Instant baselineEnd = startsAt.minus(BASELINE_GAP);
        List<Double> before = series.points().stream().filter(p -> p.ts().isBefore(baselineEnd))
                .map(MetricSource.Point::value).sorted().toList();
        Double baseline = before.isEmpty() ? null : before.get(before.size() / 2);
        List<Double> during = series.points().stream().filter(p -> !p.ts().isBefore(baselineEnd))
                .map(MetricSource.Point::value).toList();
        Double peak = during.stream().max(Double::compare).orElse(null);
        Double latest = series.points().getLast().value();
        return new MetricEvidence(id, series.service(), series.name(), baseline, peak, latest);
    }
}
