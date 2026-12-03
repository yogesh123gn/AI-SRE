package com.aisre.copilot.api;

import com.aisre.copilot.feedback.FeedbackRepository;
import com.aisre.copilot.feedback.FeedbackService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.RequestBody;
import com.aisre.copilot.changes.ChangeRepository;
import com.aisre.copilot.config.CopilotProperties;
import com.aisre.copilot.connectors.ChangeEvent;
import com.aisre.copilot.diagnosis.AnalysisRepository;
import com.aisre.copilot.diagnosis.AnalysisRepository.Analysis;
import com.aisre.copilot.diagnosis.CopilotService;
import com.aisre.copilot.incident.IncidentRepository;
import com.aisre.copilot.incident.IncidentRepository.AlertEventRow;
import com.aisre.copilot.incident.IncidentRepository.Incident;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/incidents")
public class IncidentController {

    /** Changes this long before an incident started are shown as suspects. */
    static final Duration CHANGE_LOOKBACK = Duration.ofMinutes(30);

    /** {@code cachedFrom}: for source CACHE, the incident whose analysis was reused. */
    public record AnalysisView(String source, String topRootCause, Float topConfidence, String model, Integer latencyMs,
                               Instant createdAt, UUID cachedFrom, JsonNode investigation, JsonNode verification) {}

    public record IncidentDetail(Incident incident, AnalysisView analysis, List<FeedbackRepository.Feedback> feedback,
                                 JsonNode context, List<AlertEventRow> alertEvents, List<ChangeEvent> recentChanges) {}

    /** A vote on one hypothesis of the analysis (index as shown in the detail, 0 = top). */
    public record FeedbackRequest(@NotNull @Min(0) Integer hypothesisIndex, @NotNull Boolean correct,
                                  @Size(max = 2000) String actualRootCause) {}

    private final IncidentRepository incidents;
    private final AnalysisRepository analyses;
    private final ChangeRepository changes;
    private final CopilotService copilot;
    private final FeedbackService feedbackService;
    private final FeedbackRepository feedback;
    private final CopilotProperties props;
    private final ObjectMapper mapper;

    public IncidentController(IncidentRepository incidents, AnalysisRepository analyses, ChangeRepository changes,
                              CopilotService copilot, FeedbackService feedbackService, FeedbackRepository feedback,
                              CopilotProperties props, ObjectMapper mapper) {
        this.incidents = incidents;
        this.analyses = analyses;
        this.changes = changes;
        this.copilot = copilot;
        this.feedbackService = feedbackService;
        this.feedback = feedback;
        this.props = props;
        this.mapper = mapper;
    }

    @GetMapping
    public List<Incident> list(@RequestParam(required = false) String status,
                               @RequestParam(defaultValue = "50") int limit) {
        return incidents.list(status == null ? null : status.toUpperCase(), Math.clamp(limit, 1, 500));
    }

    @GetMapping("/{id}")
    public IncidentDetail get(@PathVariable UUID id) {
        Incident incident = find(id);
        Set<String> services = new LinkedHashSet<>();
        services.add(incident.service());
        services.addAll(props.dependenciesOf(incident.service()));
        Instant to = incident.resolvedAt() != null ? incident.resolvedAt() : Instant.now();
        AnalysisView analysis = analyses.find(id).map(this::view).orElse(null);
        return new IncidentDetail(incident, analysis, feedback.list(id), incidents.contextJson(id).map(this::parse).orElse(null),
                incidents.alertEvents(id), changes.recent(services, incident.startedAt().minus(CHANGE_LOOKBACK), to));
    }

    /** Runs the analysis again, bypassing any existing analysis and the signature cache. */
    @PostMapping("/{id}/reanalyze")
    public ResponseEntity<Map<String, Object>> reanalyze(@PathVariable UUID id) {
        find(id);
        copilot.analyzeAsync(id, true);
        return ResponseEntity.accepted().body(Map.of("incidentId", id, "status", "ANALYZING"));
    }

    /**
     * Was this hypothesis right? Moves the score of the runbooks / past incidents it cited; repeated votes are
     * no-ops and a changed vote replaces the old one. 409 if the incident has no analysis yet.
     */
    @PostMapping("/{id}/feedback")
    public FeedbackService.FeedbackResult feedback(@PathVariable UUID id, @Valid @RequestBody FeedbackRequest request) {
        return feedbackService.record(id, request.hypothesisIndex(), request.correct(), request.actualRootCause());
    }

    private Incident find(UUID id) {
        return incidents.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "incident not found"));
    }

    private AnalysisView view(Analysis a) {
        return new AnalysisView(a.source(), a.topRootCause(), a.topConfidence(), a.model(), a.latencyMs(), a.createdAt(),
                a.cachedFrom(), parse(a.investigationJson()), parse(a.verificationJson()));
    }

    private JsonNode parse(String json) {
        if (json == null) {
            return null;
        }
        try {
            return mapper.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
