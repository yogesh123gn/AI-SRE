package com.aisre.copilot.diagnosis;

import com.aisre.copilot.Alerts;
import com.aisre.copilot.FakeChatModel;
import com.aisre.copilot.FakeLogSource;
import com.aisre.copilot.IntegrationTest;
import com.aisre.copilot.changes.ChangeRepository;
import com.aisre.copilot.connectors.ChangeEvent;
import com.aisre.copilot.incident.IncidentService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Failure-table row "alert storm": the same fault seen many times costs one LLM analysis. Each test uses its own
 * service name, so cached analyses from other tests (same database) can never match.
 */
@IntegrationTest
class AnalysisCacheIntegrationTest {

    /** One investigator call plus one verifier call. */
    static final int CALLS_PER_ANALYSIS = 2;

    static final String POOL_TIMEOUT = "ERROR [http-nio-8080-exec-3] c.a.d.PaymentController - payment failed\n"
            + "java.sql.SQLTransientConnectionException: HikariPool-1 - Connection is not available, "
            + "request timed out after 3000ms.\n"
            + "\tat com.zaxxer.hikari.pool.HikariPool.createTimeoutException(HikariPool.java:686)\n"
            + "\tat com.aisre.demo.PaymentController.pay(PaymentsApplication.java:54)\n";

    @Autowired CopilotService copilot;
    @Autowired IncidentService incidentService;
    @Autowired ChangeRepository changes;
    @Autowired AnalysisRepository analyses;
    @Autowired FakeChatModel llm;
    @Autowired FakeLogSource logs;
    @Autowired DiagnosisLlm diagnosisLlm;
    @Autowired JdbcClient jdbc;

    String service;

    @BeforeEach
    void setUp() {
        llm.reset();
        diagnosisLlm.resetCircuit();
        service = "cache-svc-" + UUID.randomUUID();
        logs.script(service, List.of(POOL_TIMEOUT, POOL_TIMEOUT, POOL_TIMEOUT));
    }

    @AfterEach
    void tearDown() {
        logs.reset();
    }

    @Test
    void sameFaultTenTimesInParallelCallsTheLlmOnce() throws Exception {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            ids.add(openIncident());
        }

        try (ExecutorService pool = Executors.newFixedThreadPool(10)) {
            List<Future<?>> runs = ids.stream().<Future<?>>map(id -> pool.submit(() -> copilot.analyze(id, false))).toList();
            for (Future<?> run : runs) {
                run.get();
            }
        }

        assertThat(llm.calls()).isEqualTo(CALLS_PER_ANALYSIS);
        List<String> sources = ids.stream().map(id -> analyses.find(id).orElseThrow().source()).toList();
        assertThat(sources).containsOnlyOnce("LLM").contains("CACHE").hasSize(10);

        UUID original = ids.stream().filter(id -> analyses.find(id).orElseThrow().source().equals("LLM")).findFirst().orElseThrow();
        var copy = ids.stream().map(id -> analyses.find(id).orElseThrow()).filter(a -> a.source().equals("CACHE")).findFirst().orElseThrow();
        assertThat(copy.cachedFrom()).isEqualTo(original);
        assertThat(copy.topRootCause()).isEqualTo(analyses.find(original).orElseThrow().topRootCause());
        assertThat(copy.investigationJson()).isEqualTo(analyses.find(original).orElseThrow().investigationJson());
        ids.forEach(id -> assertThat(status(id)).isEqualTo("ANALYZED"));
    }

    @Test
    void newDeployInvalidatesTheCache() {
        copilot.analyze(openIncident(), false);

        changes.insert(new ChangeEvent("deploy-" + UUID.randomUUID(), service, "deploy", "Deployed " + service + " v2",
                Alerts.now().minusSeconds(60)));
        UUID afterDeploy = openIncident();
        copilot.analyze(afterDeploy, false);

        assertThat(analyses.find(afterDeploy).orElseThrow().source()).isEqualTo("LLM");
        assertThat(llm.calls()).isEqualTo(2 * CALLS_PER_ANALYSIS);
    }

    @Test
    void incidentsWithoutLogsAreNotCached() {
        logs.reset(); // log source "unreachable": signature would be just service + alertname
        UUID first = openIncident();
        UUID second = openIncident();

        copilot.analyze(first, false);
        copilot.analyze(second, false);

        assertThat(analyses.find(second).orElseThrow().source()).isEqualTo("LLM");
        assertThat(llm.calls()).isEqualTo(2 * CALLS_PER_ANALYSIS);
    }

    @Test
    void fallbackAnalysesAreNotReused() {
        llm.mode(FakeChatModel.Mode.FAIL);
        UUID duringOutage = openIncident();
        copilot.analyze(duringOutage, false);
        assertThat(analyses.find(duringOutage).orElseThrow().source()).isEqualTo("FALLBACK");

        llm.mode(FakeChatModel.Mode.OK);
        UUID afterOutage = openIncident();
        copilot.analyze(afterOutage, false);

        assertThat(analyses.find(afterOutage).orElseThrow().source()).isEqualTo("LLM");
    }

    @Test
    void reanalyzeBypassesTheCache() {
        copilot.analyze(openIncident(), false);
        UUID second = openIncident();
        copilot.analyze(second, false);
        assertThat(analyses.find(second).orElseThrow().source()).isEqualTo("CACHE");

        copilot.analyze(second, true);

        var analysis = analyses.find(second).orElseThrow();
        assertThat(analysis.source()).isEqualTo("LLM");
        assertThat(analysis.cachedFrom()).isNull();
        assertThat(llm.calls()).isEqualTo(2 * CALLS_PER_ANALYSIS);
    }

    /** A new incident for {@link #service}: a distinct alert fingerprint (e.g. another pod) with the same fault. */
    private UUID openIncident() {
        String fp = "fp-" + UUID.randomUUID();
        Instant startsAt = Alerts.now();
        incidentService.onAlert(Alerts.firing(fp, service, startsAt));
        return jdbc.sql("SELECT id FROM incident WHERE alert_fingerprint = ?").param(fp).query(UUID.class).single();
    }

    private String status(UUID id) {
        return jdbc.sql("SELECT status FROM incident WHERE id = ?").param(id).query(String.class).single();
    }
}
