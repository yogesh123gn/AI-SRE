package com.aisre.copilot.api;

import com.aisre.copilot.changes.ChangeRepository;
import com.aisre.copilot.config.CopilotProperties;
import com.aisre.copilot.connectors.ChangeEvent;
import com.aisre.copilot.incident.IncidentRepository;
import com.aisre.copilot.incident.IncidentRepository.AlertEventRow;
import com.aisre.copilot.incident.IncidentRepository.Incident;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/incidents")
public class IncidentController {

    /** Changes this long before an incident started are shown as suspects. */
    static final Duration CHANGE_LOOKBACK = Duration.ofMinutes(30);

    public record IncidentDetail(Incident incident, List<AlertEventRow> alertEvents, List<ChangeEvent> recentChanges) {}

    private final IncidentRepository incidents;
    private final ChangeRepository changes;
    private final CopilotProperties props;

    public IncidentController(IncidentRepository incidents, ChangeRepository changes, CopilotProperties props) {
        this.incidents = incidents;
        this.changes = changes;
        this.props = props;
    }

    @GetMapping
    public List<Incident> list(@RequestParam(required = false) String status,
                               @RequestParam(defaultValue = "50") int limit) {
        return incidents.list(status == null ? null : status.toUpperCase(), Math.clamp(limit, 1, 500));
    }

    @GetMapping("/{id}")
    public IncidentDetail get(@PathVariable UUID id) {
        Incident incident = incidents.find(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "incident not found"));
        Set<String> services = new LinkedHashSet<>();
        services.add(incident.service());
        services.addAll(props.dependenciesOf(incident.service()));
        Instant to = incident.resolvedAt() != null ? incident.resolvedAt() : Instant.now();
        return new IncidentDetail(incident, incidents.alertEvents(id),
                changes.recent(services, incident.startedAt().minus(CHANGE_LOOKBACK), to));
    }
}
