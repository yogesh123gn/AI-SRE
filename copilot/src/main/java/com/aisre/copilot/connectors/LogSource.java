package com.aisre.copilot.connectors;

import java.time.Instant;
import java.util.List;

/** Fetches log lines for a service around an alert. v1 adapter: Loki (M4). */
public interface LogSource {

    record LogLine(Instant ts, String line) {}

    String type();

    List<LogLine> fetch(String service, Instant from, Instant to, int limit);
}
