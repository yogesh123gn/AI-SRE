package com.aisre.copilot.connectors.loki;

import com.aisre.copilot.config.CopilotProperties;
import com.aisre.copilot.connectors.HttpClients;
import com.aisre.copilot.connectors.LogSource;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Loki {@code /loki/api/v1/query_range} with the LogQL template from {@code copilot.log-source.query}. */
@Component
@ConditionalOnProperty(name = "copilot.log-source.type", havingValue = "loki")
public class LokiLogSource implements LogSource {

    private final RestClient http;
    private final String queryTemplate;

    public LokiLogSource(RestClient.Builder builder, CopilotProperties props) {
        this.http = HttpClients.create(builder, props.logSource().url());
        this.queryTemplate = props.logSource().query();
    }

    @Override
    public String type() {
        return "loki";
    }

    @Override
    public List<LogLine> fetch(String service, Instant from, Instant to, int limit) {
        JsonNode body = http.get()
                .uri(u -> u.path("/loki/api/v1/query_range")
                        .queryParam("query", "{q}")
                        .queryParam("start", nanos(from))
                        .queryParam("end", nanos(to))
                        .queryParam("limit", limit)
                        .queryParam("direction", "backward")
                        .build(HttpClients.fill(queryTemplate, service)))
                .retrieve()
                .body(JsonNode.class);
        return parse(body);
    }

    static List<LogLine> parse(JsonNode body) {
        List<LogLine> lines = new ArrayList<>();
        if (body == null) {
            return lines;
        }
        for (JsonNode stream : body.path("data").path("result")) {
            for (JsonNode value : stream.path("values")) {
                long ns = Long.parseLong(value.get(0).asText());
                lines.add(new LogLine(Instant.ofEpochSecond(0, ns), value.get(1).asText()));
            }
        }
        lines.sort(Comparator.comparing(LogLine::ts));
        return lines;
    }

    private static String nanos(Instant t) {
        return t.getEpochSecond() + String.format("%09d", t.getNano());
    }
}
