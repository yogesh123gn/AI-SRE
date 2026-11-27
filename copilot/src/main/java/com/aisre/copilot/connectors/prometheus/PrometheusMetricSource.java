package com.aisre.copilot.connectors.prometheus;

import com.aisre.copilot.config.CopilotProperties;
import com.aisre.copilot.connectors.HttpClients;
import com.aisre.copilot.connectors.MetricSource;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Prometheus {@code /api/v1/query_range} for every query in {@code copilot.metric-source.queries}.
 * Works with anything that speaks the Prometheus API (Thanos, Mimir, VictoriaMetrics).
 */
@Component
@ConditionalOnProperty(name = "copilot.metric-source.type", havingValue = "prometheus")
public class PrometheusMetricSource implements MetricSource {

    private static final Duration STEP = Duration.ofSeconds(15);

    private final RestClient http;
    private final Map<String, String> queries;

    public PrometheusMetricSource(RestClient.Builder builder, CopilotProperties props) {
        this.http = HttpClients.create(builder, props.metricSource().url());
        this.queries = props.metricSource().queries();
    }

    @Override
    public String type() {
        return "prometheus";
    }

    @Override
    public List<Series> fetch(String service, Instant from, Instant to) {
        List<Series> series = new ArrayList<>();
        for (var q : queries.entrySet()) {
            JsonNode body = http.get()
                    .uri(u -> u.path("/api/v1/query_range")
                            .queryParam("query", "{q}")
                            .queryParam("start", from.getEpochSecond())
                            .queryParam("end", to.getEpochSecond())
                            .queryParam("step", STEP.toSeconds())
                            .build(HttpClients.fill(q.getValue(), service)))
                    .retrieve()
                    .body(JsonNode.class);
            series.add(new Series(q.getKey(), service, parsePoints(body)));
        }
        return series;
    }

    /** Points of the first result series (queries are expected to aggregate to one series per service). */
    static List<Point> parsePoints(JsonNode body) {
        List<Point> points = new ArrayList<>();
        if (body == null) {
            return points;
        }
        JsonNode result = body.path("data").path("result");
        if (!result.isArray() || result.isEmpty()) {
            return points;
        }
        for (JsonNode v : result.get(0).path("values")) {
            double value;
            try {
                value = Double.parseDouble(v.get(1).asText());
            } catch (NumberFormatException e) {
                continue;
            }
            if (!Double.isNaN(value) && !Double.isInfinite(value)) {
                points.add(new Point(Instant.ofEpochMilli((long) (v.get(0).asDouble() * 1000)), value));
            }
        }
        return points;
    }
}
