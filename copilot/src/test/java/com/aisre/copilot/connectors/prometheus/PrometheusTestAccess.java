package com.aisre.copilot.connectors.prometheus;

import com.aisre.copilot.connectors.MetricSource;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/** Exposes package-private parsing to tests in other packages. */
public final class PrometheusTestAccess {
    private PrometheusTestAccess() {}

    public static List<MetricSource.Point> parsePoints(JsonNode body) {
        return PrometheusMetricSource.parsePoints(body);
    }
}
