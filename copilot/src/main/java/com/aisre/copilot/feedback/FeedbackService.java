package com.aisre.copilot.feedback;

import com.aisre.copilot.config.CopilotProperties;
import com.aisre.copilot.diagnosis.AnalysisRepository;
import com.aisre.copilot.incident.IncidentRepository;
import com.aisre.copilot.knowledge.KnowledgeRepository;
import com.aisre.copilot.knowledge.KnowledgeRepository.SourceStatus;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Feedback memory: a vote on a hypothesis moves the score of every knowledge source (runbook, past incident) that
 * hypothesis cited, by +1 (correct) or -1 (wrong). A source whose score drops to
 * {@code copilot.knowledge.quarantine-score} is QUARANTINED and no longer retrieved. Evidence ids (LOG, MET, CH,
 * ALERT) are facts about this incident, not memory, and are never scored.
 *
 * <p>One vote per hypothesis: repeating it changes nothing, changing it reverses the earlier delta.
 */
@Service
public class FeedbackService {

    public record FeedbackResult(UUID incidentId, int hypothesisIndex, boolean correct, int scoreDelta,
                                 List<SourceStatus> knowledge) {}

    private static final Logger log = LoggerFactory.getLogger(FeedbackService.class);

    private final IncidentRepository incidents;
    private final AnalysisRepository analyses;
    private final FeedbackRepository feedback;
    private final KnowledgeRepository knowledge;
    private final ObjectMapper mapper;
    private final double quarantineScore;

    public FeedbackService(IncidentRepository incidents, AnalysisRepository analyses, FeedbackRepository feedback,
                           KnowledgeRepository knowledge, ObjectMapper mapper, CopilotProperties props) {
        this.incidents = incidents;
        this.analyses = analyses;
        this.feedback = feedback;
        this.knowledge = knowledge;
        this.mapper = mapper;
        this.quarantineScore = props.knowledge().quarantineScore();
    }

    @Transactional
    public FeedbackResult record(UUID incidentId, int hypothesisIndex, boolean correct, String actualRootCause) {
        incidents.find(incidentId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "incident not found"));
        var analysis = analyses.find(incidentId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.CONFLICT, "incident has no analysis yet"));
        JsonNode investigation = parse(analysis.investigationJson());
        JsonNode hypotheses = investigation.path("hypotheses");
        if (hypothesisIndex < 0 || hypothesisIndex >= hypotheses.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "hypothesisIndex must be between 0 and " + (hypotheses.size() - 1));
        }

        Optional<Boolean> previous = feedback.upsert(incidentId, hypothesisIndex, correct, blankToNull(actualRootCause));
        int delta = delta(previous, correct);

        List<SourceStatus> scored = new ArrayList<>();
        for (Map.Entry<String, String> cited : citedKnowledge(investigation, hypotheses.get(hypothesisIndex)).entrySet()) {
            String kind = cited.getValue();
            String source = cited.getKey();
            if (delta != 0) {
                knowledge.adjustScore(kind, source, delta, quarantineScore).ifPresent(s -> {
                    scored.add(s);
                    if ("QUARANTINED".equals(s.status())) {
                        log.warn("{} {} quarantined after feedback (score {})", kind, source, s.score());
                    }
                });
            } else {
                knowledge.status(kind, source).ifPresent(scored::add);
            }
        }
        return new FeedbackResult(incidentId, hypothesisIndex, correct, delta, scored);
    }

    /** +1 / -1 for a first vote, 0 for a repeat, +2 / -2 for a changed vote (undo the old one, apply the new one). */
    static int delta(Optional<Boolean> previous, boolean correct) {
        int vote = correct ? 1 : -1;
        if (previous.isEmpty()) {
            return vote;
        }
        return previous.get() == correct ? 0 : 2 * vote;
    }

    /** source -> kind for the knowledge sources a hypothesis cited (via the analysis' RB ids). */
    private static Map<String, String> citedKnowledge(JsonNode investigation, JsonNode ranked) {
        Map<String, JsonNode> byId = new LinkedHashMap<>();
        investigation.path("sources").forEach(s -> byId.put(s.path("id").asText(), s));
        Map<String, String> cited = new LinkedHashMap<>();
        ranked.path("hypothesis").path("sourceIds").forEach(id -> {
            JsonNode s = byId.get(id.asText());
            if (s != null && !s.path("source").asText().isEmpty()) {
                cited.put(s.path("source").asText(), s.path("kind").asText());
            }
        });
        return cited;
    }

    private JsonNode parse(String json) {
        try {
            return json == null ? mapper.createObjectNode() : mapper.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
