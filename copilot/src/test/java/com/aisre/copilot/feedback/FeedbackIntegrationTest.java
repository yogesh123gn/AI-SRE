package com.aisre.copilot.feedback;

import com.aisre.copilot.Alerts;
import com.aisre.copilot.IntegrationTest;
import com.aisre.copilot.diagnosis.AnalysisRepository;
import com.aisre.copilot.diagnosis.AnalysisRepository.Source;
import com.aisre.copilot.incident.IncidentService;
import com.aisre.copilot.knowledge.KnowledgeRepository;
import com.aisre.copilot.knowledge.KnowledgeRepository.SourceStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feedback memory. Analyses and knowledge rows are written directly (no LLM, no embeddings), each test with its
 * own runbook names, so the scores asserted here belong to this test alone.
 */
@IntegrationTest
class FeedbackIntegrationTest {

    @Autowired TestRestTemplate http;
    @Autowired IncidentService incidentService;
    @Autowired AnalysisRepository analyses;
    @Autowired KnowledgeRepository knowledge;
    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper mapper;

    String poolRunbook;
    String deployRunbook;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString();
        poolRunbook = "test-pool-" + suffix;
        deployRunbook = "test-deploy-" + suffix;
        storeRunbook(poolRunbook, 3);
        storeRunbook(deployRunbook, 2);
    }

    @Test
    void correctVoteRaisesOnlyTheRunbooksThatHypothesisCited() throws Exception {
        UUID id = analyzedIncident();

        ResponseEntity<String> r = vote(id, 0, true, null);

        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode body = mapper.readTree(r.getBody());
        assertThat(body.path("scoreDelta").asInt()).isEqualTo(1);
        assertThat(body.path("knowledge")).hasSize(1);               // CH1 is evidence, not memory: not scored
        assertThat(score(poolRunbook)).isEqualTo(1);
        assertThat(score(deployRunbook)).isZero();
        assertThat(knowledge.status("RUNBOOK", poolRunbook).orElseThrow().chunks())
                .as("every chunk of the runbook moves together").isEqualTo(3);
    }

    @Test
    void twoWrongVotesQuarantineARunbookAndActivateRestoresIt() {
        vote(analyzedIncident(), 1, false, "it was the pool");
        assertThat(status(deployRunbook)).isEqualTo("ACTIVE");

        vote(analyzedIncident(), 1, false, null);

        assertThat(score(deployRunbook)).isEqualTo(-2);
        assertThat(status(deployRunbook)).isEqualTo("QUARANTINED");
        assertThat(knowledge.sources("QUARANTINED")).extracting(SourceStatus::source).contains(deployRunbook);

        ResponseEntity<String> r = http.postForEntity("/api/knowledge/sources/runbook/" + deployRunbook + "/activate",
                null, String.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(status(deployRunbook)).isEqualTo("ACTIVE");
        assertThat(score(deployRunbook)).isZero();
    }

    @Test
    void repeatingAVoteChangesNothingAndChangingItReversesIt() {
        UUID id = analyzedIncident();

        vote(id, 0, true, null);
        vote(id, 0, true, null);
        assertThat(score(poolRunbook)).as("double click").isEqualTo(1);

        vote(id, 0, false, "actually a bad deploy");
        assertThat(score(poolRunbook)).as("+1 undone, -1 applied").isEqualTo(-1);
        assertThat(jdbc.sql("SELECT count(*) FROM feedback WHERE incident_id = ?").param(id).query(Long.class).single())
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT actual_root_cause FROM feedback WHERE incident_id = ?").param(id)
                .query(String.class).single()).isEqualTo("actually a bad deploy");
    }

    @Test
    void feedbackIsShownInTheIncidentDetail() throws Exception {
        UUID id = analyzedIncident();
        vote(id, 0, true, null);

        JsonNode detail = mapper.readTree(http.getForObject("/api/incidents/" + id, String.class));

        assertThat(detail.path("feedback")).hasSize(1);
        assertThat(detail.path("feedback").get(0).path("correct").asBoolean()).isTrue();
    }

    @Test
    void badRequestsAreRejected() {
        UUID id = analyzedIncident();
        assertThat(vote(id, 5, true, null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(vote(id, -1, true, null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(http.postForEntity("/api/incidents/" + id + "/feedback", Map.of("hypothesisIndex", 0), String.class)
                .getStatusCode()).as("correct is required").isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(vote(UUID.randomUUID(), 0, true, null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(vote(openIncident(), 0, true, null).getStatusCode()).as("no analysis yet").isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void analysisWhoseTopHypothesisWasVotedWrongIsNoLongerReused() {
        String signature = "sig-" + UUID.randomUUID();
        UUID original = analyzedIncident();
        jdbc.sql("UPDATE incident SET signature = ? WHERE id = ?").params(signature, original).update();
        UUID later = openIncident();
        assertThat(analyses.findReusable(signature, later, Duration.ofHours(6))).isPresent();

        vote(original, 1, false, null);
        assertThat(analyses.findReusable(signature, later, Duration.ofHours(6)))
                .as("a wrong vote on a lower hypothesis keeps the cache").isPresent();

        vote(original, 0, false, null);
        assertThat(analyses.findReusable(signature, later, Duration.ofHours(6))).isEmpty();
    }

    @Test
    void wrongVoteOnACachedCopyAlsoStopsReuse() {
        String signature = "sig-" + UUID.randomUUID();
        UUID original = analyzedIncident();
        jdbc.sql("UPDATE incident SET signature = ? WHERE id = ?").params(signature, original).update();
        UUID copy = openIncident();
        analyses.insertCopy(copy, analyses.find(original).orElseThrow(), 1);

        vote(copy, 0, false, null);

        assertThat(analyses.findReusable(signature, openIncident(), Duration.ofHours(6))).isEmpty();
        assertThat(score(poolRunbook)).as("the copy cites the same runbook").isEqualTo(-1);
    }

    // --- helpers -----------------------------------------------------------------------------------------------

    private ResponseEntity<String> vote(UUID incident, int index, boolean correct, String actual) {
        Map<String, Object> body = new java.util.HashMap<>(Map.of("hypothesisIndex", index, "correct", correct));
        if (actual != null) {
            body.put("actualRootCause", actual);
        }
        return http.postForEntity("/api/incidents/" + incident + "/feedback", body, String.class);
    }

    /** An incident with an LLM analysis: hypothesis 0 cites the pool runbook (RB1) and a deploy (CH1), 1 the deploy runbook. */
    private UUID analyzedIncident() {
        UUID id = openIncident();
        String investigation = """
                {"summary": "pool exhausted",
                 "hypotheses": [
                   {"hypothesis": {"rootCause": "connection pool exhausted", "service": "payments-service",
                                   "evidenceFor": [], "evidenceAgainst": [], "confidence": 0.8,
                                   "mitigateNow": "raise pool", "fixProperly": "fix leak", "sourceIds": ["RB1", "CH1"]},
                    "investigatorConfidence": 0.8, "verdict": null, "droppedSourceIds": []},
                   {"hypothesis": {"rootCause": "bad deploy", "service": "payments-service",
                                   "evidenceFor": [], "evidenceAgainst": [], "confidence": 0.3,
                                   "mitigateNow": "roll back", "fixProperly": "test", "sourceIds": ["RB2"]},
                    "investigatorConfidence": 0.3, "verdict": null, "droppedSourceIds": []}
                 ],
                 "sources": [
                   {"id": "RB1", "docId": "d1", "kind": "RUNBOOK", "source": "%s", "title": "Pool"},
                   {"id": "RB2", "docId": "d2", "kind": "RUNBOOK", "source": "%s", "title": "Deploy"}
                 ],
                 "gaps": [], "error": null}""".formatted(poolRunbook, deployRunbook);
        analyses.insert(id, Source.LLM, investigation, null, "connection pool exhausted", 0.8, "fake-model", 10);
        jdbc.sql("UPDATE incident SET status = 'ANALYZED' WHERE id = ?").param(id).update();
        return id;
    }

    private UUID openIncident() {
        String fp = "fp-" + UUID.randomUUID();
        incidentService.onAlert(Alerts.firing(fp, "payments-service", Alerts.now()));
        return jdbc.sql("SELECT id FROM incident WHERE alert_fingerprint = ?").param(fp).query(UUID.class).single();
    }

    /** A runbook as RunbookLoader stores it (one row per section), without an embedding. */
    private void storeRunbook(String source, int sections) {
        for (int i = 0; i < sections; i++) {
            jdbc.sql("""
                            INSERT INTO vector_store(content, metadata) VALUES (?, jsonb_build_object(
                              'kind', 'RUNBOOK', 'source', ?::text, 'title', ?::text, 'section', ?::text,
                              'position', ?::int, 'status', 'ACTIVE', 'score', 0))""")
                    .params("section " + i, source, "Title " + source, "S" + i, i)
                    .update();
        }
    }

    private double score(String source) {
        return knowledge.status("RUNBOOK", source).orElseThrow().score();
    }

    private String status(String source) {
        return knowledge.status("RUNBOOK", source).orElseThrow().status();
    }
}
