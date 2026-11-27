package com.aisre.copilot;

import com.aisre.copilot.connectors.LogSource;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Log source for tests. Services without scripted lines fail like an unreachable Loki, which is what most tests
 * expect; {@link #script} gives a service error lines (time-stamped just before the query's end).
 */
public class FakeLogSource implements LogSource {

    private final Map<String, List<String>> lines = new ConcurrentHashMap<>();

    public void script(String service, List<String> errorLines) {
        lines.put(service, List.copyOf(errorLines));
    }

    public void reset() {
        lines.clear();
    }

    @Override
    public String type() {
        return "fake";
    }

    @Override
    public List<LogLine> fetch(String service, Instant from, Instant to, int limit) {
        List<String> scripted = lines.get(service);
        if (scripted == null) {
            throw new IllegalStateException("fake log source: " + service + " unreachable");
        }
        Instant ts = to.minusSeconds(5);
        return scripted.stream().limit(limit).map(l -> new LogLine(ts, l)).toList();
    }
}
