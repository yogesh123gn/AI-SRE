package com.aisre.copilot.connectors;

import com.aisre.copilot.connectors.loki.LokiTestAccess;
import com.aisre.copilot.connectors.prometheus.PrometheusTestAccess;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class ConnectorParsingTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void lokiStreamsAreMergedAndSortedByTime() throws Exception {
        var body = mapper.readTree("""
                {"status":"success","data":{"resultType":"streams","result":[
                  {"stream":{"app":"payments-service","level":"ERROR"},"values":[
                    ["1795711982000000000","ERROR b"],["1795711981000000000","ERROR a"]]},
                  {"stream":{"app":"payments-service","level":"WARN"},"values":[["1795711981500000000","WARN c"]]}]}}""");

        var lines = LokiTestAccess.parse(body);

        assertThat(lines).extracting(LogSource.LogLine::line).containsExactly("ERROR a", "WARN c", "ERROR b");
        assertThat(lines.getFirst().ts()).isEqualTo(Instant.ofEpochSecond(1795711981));
    }

    @Test
    void prometheusSkipsNaN() throws Exception {
        var body = mapper.readTree("""
                {"status":"success","data":{"resultType":"matrix","result":[
                  {"metric":{},"values":[[1795711980,"0.01"],[1795711995,"NaN"],[1795712010,"0.93"]]}]}}""");

        var points = PrometheusTestAccess.parsePoints(body);

        assertThat(points).extracting(MetricSource.Point::value).containsExactly(0.01, 0.93);
    }

    @Test
    void fillsServiceIntoTemplates() {
        assertThat(HttpClients.fill("{app=\"{{service}}\"} |= \"ERROR\"", "orders-service"))
                .isEqualTo("{app=\"orders-service\"} |= \"ERROR\"");
    }
}
