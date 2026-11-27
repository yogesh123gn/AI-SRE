package com.aisre.copilot.diagnosis;

import com.aisre.copilot.Alerts;
import com.aisre.copilot.FakeChatModel;
import com.aisre.copilot.IntegrationTest;
import com.aisre.copilot.changes.ChangeRepository;
import com.aisre.copilot.connectors.ChangeEvent;
import com.aisre.copilot.incident.IncidentService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Analysis flow with a scripted LLM. Loki and Prometheus are unreachable here, which is itself a tested case. */
@IntegrationTest
class CopilotServiceIntegrationTest {

    @Autowired CopilotService copilot;
    @Autowired IncidentService incidentService;
    @Autowired ChangeRepository changes;
    @Autowired AnalysisRepository analyses;
    @Autowired FakeChatModel llm;
    @Autowired DiagnosisLlm diagnosisLlm;
    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper mapper;

    /** One investigator call plus one verifier call. */
    static final int CALLS_PER_ANALYSIS = 2;

    @BeforeEach
    void resetLlm() {
        llm.reset();
        diagnosisLlm.resetGuards();
    }

    @Test
    void analysisCitesTheDeployRanksWithVerifierAndNotesMissingData() throws Exception {
        UUID id = openIncidentAfterDeploy();

        copilot.analyze(id, false);

        var analysis = analyses.find(id).orElseThrow();
        assertThat(analysis.source()).isEqualTo("LLM");
        assertThat(analysis.model()).isEqualTo(FakeChatModel.MODEL);
        assertThat(analysis.topRootCause()).isEqualTo("payments-service v2 deploy introduced a bug");
        JsonNode inv = mapper.readTree(analysis.investigationJson());
        JsonNode top = inv.path("hypotheses").get(0);
        // RB9 does not exist -> dropped and the hypothesis is penalised; CH1 (the deploy) is kept
        assertThat(top.path("droppedSourceIds").toString()).contains("RB9");
        assertThat(top.path("hypothesis").path("sourceIds").toString()).contains("CH1").doesNotContain("RB9");
        assertThat(top.path("hypothesis").path("confidence").asDouble()).isEqualTo(0.35);
        assertThat(inv.path("gaps").toString()).contains("logs for payments-service").contains("metrics for payments-service");
        assertThat(status(id)).isEqualTo("ANALYZED");
        assertThat(llm.prompts().getFirst()).contains("[CH1]").contains("Deployed payments-service v2");
    }

    @Test
    void secondAnalyzeIsANoOpButReanalyzeRunsAgain() {
        UUID id = openIncidentAfterDeploy();
        copilot.analyze(id, false);
        int calls = llm.calls();

        copilot.analyze(id, false);
        assertThat(llm.calls()).isEqualTo(calls);

        copilot.analyze(id, true);
        assertThat(llm.calls()).isEqualTo(calls * 2);
        assertThat(analyses.find(id)).isPresent();
    }

    @Test
    void llmOutageSavesRetrievalOnlyFallback() {
        UUID id = openIncidentAfterDeploy();
        llm.mode(FakeChatModel.Mode.FAIL);

        copilot.analyze(id, false);

        var analysis = analyses.find(id).orElseThrow();
        assertThat(analysis.source()).isEqualTo("FALLBACK");
        assertThat(analysis.investigationJson()).contains("simulated LLM outage");
        assertThat(status(id)).isEqualTo("ANALYZED");
        assertThat(llm.calls()).as("investigator tried max-attempts times").isEqualTo(3);
    }

    @Test
    void transientLlmErrorIsRetried() {
        UUID id = openIncidentAfterDeploy();
        llm.mode(FakeChatModel.Mode.FAIL_ONCE);

        copilot.analyze(id, false);

        assertThat(analyses.find(id).orElseThrow().source()).isEqualTo("LLM");
        assertThat(llm.calls()).as("failed investigator + retried investigator + verifier").isEqualTo(3);
    }

    @Test
    void permanentLlmErrorIsNotRetried() {
        UUID id = openIncidentAfterDeploy();
        llm.mode(FakeChatModel.Mode.BAD_KEY);

        copilot.analyze(id, false);

        var analysis = analyses.find(id).orElseThrow();
        assertThat(analysis.source()).isEqualTo("FALLBACK");
        assertThat(analysis.investigationJson()).contains("invalid API key");
        assertThat(llm.calls()).isEqualTo(1);
    }

    @Test
    void hangingLlmTimesOutIntoFallback() {
        UUID id = openIncidentAfterDeploy();
        llm.mode(FakeChatModel.Mode.SLOW);
        long start = System.nanoTime();

        copilot.analyze(id, false);

        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        var analysis = analyses.find(id).orElseThrow();
        assertThat(analysis.source()).isEqualTo("FALLBACK");
        assertThat(analysis.investigationJson()).contains("timed out after 2000 ms");
        // 3 attempts x 2 s timeout + backoff; the fake sleeps 30 s, so this proves the calls were cut off
        assertThat(elapsedMs).isLessThan(15_000);
    }

    @Test
    void circuitOpensAfterRepeatedFailuresAndSkipsTheLlm() {
        llm.mode(FakeChatModel.Mode.FAIL);
        copilot.analyze(openIncidentAfterDeploy(), false);   // 3 failed attempts
        copilot.analyze(openIncidentAfterDeploy(), false);   // 4th failure opens the circuit; no more attempts
        assertThat(llm.calls()).isEqualTo(4);
        assertThat(diagnosisLlm.circuitState()).isEqualTo(CircuitBreaker.State.OPEN);

        UUID id = openIncidentAfterDeploy();
        copilot.analyze(id, false);

        assertThat(llm.calls()).as("open circuit: LLM not called").isEqualTo(4);
        var analysis = analyses.find(id).orElseThrow();
        assertThat(analysis.source()).isEqualTo("FALLBACK");
        assertThat(analysis.investigationJson()).contains("CircuitBreaker 'llm' is OPEN");
    }

    @Test
    void verifierOutageKeepsUnverifiedHypothesesAtLowerConfidence() throws Exception {
        UUID id = openIncidentAfterDeploy();
        llm.mode(FakeChatModel.Mode.VERIFIER_FAILS);

        copilot.analyze(id, false);

        var analysis = analyses.find(id).orElseThrow();
        assertThat(analysis.source()).isEqualTo("LLM");
        assertThat(analysis.verificationJson()).isNull();
        JsonNode inv = mapper.readTree(analysis.investigationJson());
        assertThat(inv.path("gaps").toString()).contains("verifier unavailable");
        // 0.7 halved for the unknown source, then x0.75 because it was not verified
        assertThat(inv.path("hypotheses").get(0).path("hypothesis").path("confidence").asDouble()).isEqualTo(0.26);
    }

    @Test
    void overRateLimitFallsBackWithoutCallingTheLlmOrOpeningTheCircuit() {
        diagnosisLlm.limitRate(CALLS_PER_ANALYSIS, Duration.ofHours(1), Duration.ZERO);
        copilot.analyze(openIncidentAfterDeploy(), false);           // uses both permits
        UUID throttled = openIncidentAfterDeploy();

        copilot.analyze(throttled, false);

        var analysis = analyses.find(throttled).orElseThrow();
        assertThat(analysis.source()).isEqualTo("FALLBACK");
        assertThat(analysis.investigationJson()).contains("RateLimiter 'llm' does not permit further calls");
        assertThat(llm.calls()).as("throttled call never reached the LLM").isEqualTo(CALLS_PER_ANALYSIS);
        assertThat(diagnosisLlm.circuitState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void callWaitsForTheNextRateLimitPeriod() {
        diagnosisLlm.limitRate(CALLS_PER_ANALYSIS, Duration.ofSeconds(1), Duration.ofSeconds(5));
        copilot.analyze(openIncidentAfterDeploy(), false);
        UUID next = openIncidentAfterDeploy();

        copilot.analyze(next, false);

        assertThat(analyses.find(next).orElseThrow().source()).isEqualTo("LLM");
        assertThat(llm.calls()).isEqualTo(2 * CALLS_PER_ANALYSIS);
    }

    private UUID openIncidentAfterDeploy() {
        String fp = "fp-" + UUID.randomUUID();
        Instant startsAt = Alerts.now();
        changes.insert(new ChangeEvent("deploy-" + UUID.randomUUID(), "payments-service", "deploy",
                "Deployed payments-service v2", startsAt.minusSeconds(120)));
        incidentService.onAlert(Alerts.firing(fp, "payments-service", startsAt));
        return jdbc.sql("SELECT id FROM incident WHERE alert_fingerprint = ?").param(fp).query(UUID.class).single();
    }

    private String status(UUID id) {
        return jdbc.sql("SELECT status FROM incident WHERE id = ?").param(id).query(String.class).single();
    }
}
