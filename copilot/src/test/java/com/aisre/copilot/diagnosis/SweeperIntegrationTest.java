package com.aisre.copilot.diagnosis;

import com.aisre.copilot.Alerts;
import com.aisre.copilot.FakeChatModel;
import com.aisre.copilot.IntegrationTest;
import com.aisre.copilot.diagnosis.IncidentSweeper.SweepReport;
import com.aisre.copilot.diagnosis.IncidentSweeper.Thresholds;
import com.aisre.copilot.incident.IncidentService;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Failure-table row "app dies between incident and analysis", and FALLBACK retries. Each test backdates its own
 * incident by a day and sweeps with 23 h thresholds, so incidents other tests left in the shared database (all
 * younger) are never swept.
 */
@IntegrationTest
class SweeperIntegrationTest {

    static final Duration OLD = Duration.ofHours(23);
    static final Thresholds THRESHOLDS = new Thresholds(OLD, OLD, OLD, 3);

    @Autowired IncidentSweeper sweeper;
    @Autowired CopilotService copilot;
    @Autowired IncidentService incidentService;
    @Autowired AnalysisRepository analyses;
    @Autowired FakeChatModel llm;
    @Autowired DiagnosisLlm diagnosisLlm;
    @Autowired JdbcClient jdbc;

    @BeforeEach
    void setUp() {
        llm.reset();
        diagnosisLlm.resetGuards();
    }

    @Test
    void incidentLeftOpenByACrashIsAnalyzed() {
        UUID id = openIncident();           // auto-analyze is off: like a crash right after the incident commit
        backdateStatus(id);

        SweepReport report = sweeper.sweep(THRESHOLDS);

        assertThat(report.stuckOpen()).isEqualTo(1);
        awaitStatus(id, "ANALYZED");
        assertThat(analyses.find(id).orElseThrow().source()).isEqualTo("LLM");
    }

    @Test
    void recentOpenIncidentIsLeftAlone() {
        UUID id = openIncident();

        sweeper.sweep(THRESHOLDS);

        assertThat(status(id)).isEqualTo("OPEN");
        assertThat(llm.calls()).isZero();
    }

    @Test
    void runThatDiedMidAnalysisIsRedone() {
        UUID id = openIncident();
        jdbc.sql("UPDATE incident SET status = 'ANALYZING', analysis_attempts = 1 WHERE id = ?").param(id).update();
        backdateStatus(id);

        SweepReport report = sweeper.sweep(THRESHOLDS);

        assertThat(report.staleAnalyzing()).isEqualTo(1);
        awaitStatus(id, "ANALYZED");
        assertThat(analyses.find(id).orElseThrow().source()).isEqualTo("LLM");
        assertThat(attempts(id)).isEqualTo(2);
    }

    @Test
    void runThatDiedAfterSavingIsJustMarkedAnalyzed() {
        UUID id = openIncident();
        copilot.analyze(id, false);
        int calls = llm.calls();
        jdbc.sql("UPDATE incident SET status = 'ANALYZING' WHERE id = ?").param(id).update();
        backdateStatus(id);

        SweepReport report = sweeper.sweep(THRESHOLDS);

        assertThat(report.completed()).isEqualTo(1);
        assertThat(status(id)).isEqualTo("ANALYZED");
        assertThat(llm.calls()).as("no new LLM analysis").isEqualTo(calls);
    }

    @Test
    void fallbackIsReplacedOnceTheLlmIsBack() {
        UUID id = fallbackIncident();
        llm.mode(FakeChatModel.Mode.OK);

        SweepReport report = sweeper.sweep(THRESHOLDS);

        assertThat(report.fallbacksRetried()).isEqualTo(1);
        await().atMost(Duration.ofSeconds(30)).until(() ->
                analyses.find(id).map(a -> a.source().equals("LLM")).orElse(false));
        awaitStatus(id, "ANALYZED");
        assertThat(attempts(id)).isEqualTo(2);
        assertThat(sweeper.sweep(THRESHOLDS).fallbacksRetried()).as("swept again: nothing left to retry").isZero();
    }

    @Test
    void fallbackRetriesStopAtMaxAttempts() {
        UUID id = fallbackIncident();
        jdbc.sql("UPDATE incident SET analysis_attempts = 3 WHERE id = ?").param(id).update();
        llm.mode(FakeChatModel.Mode.OK);
        int calls = llm.calls();

        SweepReport report = sweeper.sweep(THRESHOLDS);

        assertThat(report.fallbacksRetried()).isZero();
        assertThat(analyses.find(id).orElseThrow().source()).isEqualTo("FALLBACK");
        assertThat(llm.calls()).isEqualTo(calls);
    }

    @Test
    void fallbacksAreNotRetriedWhileTheCircuitIsOpen() {
        UUID id = fallbackIncident();                       // 3 failed calls
        copilot.analyze(openIncident(), false);             // 4th failure opens the circuit
        assertThat(diagnosisLlm.circuitState()).isEqualTo(CircuitBreaker.State.OPEN);

        SweepReport report = sweeper.sweep(THRESHOLDS);

        assertThat(report.fallbacksRetried()).isZero();
        assertThat(status(id)).isEqualTo("ANALYZED");
        assertThat(analyses.find(id).orElseThrow().source()).isEqualTo("FALLBACK");
    }

    /** An incident analyzed during an LLM outage, its FALLBACK made a day ago. */
    private UUID fallbackIncident() {
        llm.mode(FakeChatModel.Mode.FAIL);
        UUID id = openIncident();
        copilot.analyze(id, false);
        assertThat(analyses.find(id).orElseThrow().source()).isEqualTo("FALLBACK");
        jdbc.sql("UPDATE analysis SET created_at = now() - interval '1 day' WHERE incident_id = ?").param(id).update();
        return id;
    }

    private UUID openIncident() {
        String fp = "fp-" + UUID.randomUUID();
        incidentService.onAlert(Alerts.firing(fp, "payments-service", Alerts.now()));
        return jdbc.sql("SELECT id FROM incident WHERE alert_fingerprint = ?").param(fp).query(UUID.class).single();
    }

    private void backdateStatus(UUID id) {
        jdbc.sql("UPDATE incident SET status_changed_at = now() - interval '1 day' WHERE id = ?").param(id).update();
    }

    private void awaitStatus(UUID id, String expected) {
        await().atMost(Duration.ofSeconds(30)).until(() -> status(id).equals(expected));
    }

    private String status(UUID id) {
        return jdbc.sql("SELECT status FROM incident WHERE id = ?").param(id).query(String.class).single();
    }

    private int attempts(UUID id) {
        return jdbc.sql("SELECT analysis_attempts FROM incident WHERE id = ?").param(id).query(Integer.class).single();
    }
}
