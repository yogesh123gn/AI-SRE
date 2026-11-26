package com.aisre.copilot.connectors;

import java.time.Instant;
import java.util.List;

/** Runs the configured metric queries for a service around an alert. v1 adapter: Prometheus (M4). */
public interface MetricSource {

    record Point(Instant ts, double value) {}

    record Series(String name, String service, List<Point> points) {}

    String type();

    List<Series> fetch(String service, Instant from, Instant to);
}
