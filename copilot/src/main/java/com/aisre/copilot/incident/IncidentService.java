package com.aisre.copilot.incident;

import com.aisre.copilot.connectors.AlertEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Idempotent alert handling. Alertmanager and Kafka both deliver at least once; the alert_event primary key
 * and the partial unique index on open incidents make each incident get created exactly once.
 */
@Service
public class IncidentService {

    public enum Outcome { DUPLICATE, OPENED, ATTACHED, RESOLVED, RESOLVED_NO_INCIDENT }

    public record IncidentOpened(UUID incidentId, String service, String alertname) {}

    public record IncidentResolved(UUID incidentId, String service, String alertname) {}

    private static final Logger log = LoggerFactory.getLogger(IncidentService.class);

    private final IncidentRepository repo;
    private final ApplicationEventPublisher events;
    private final ObjectMapper mapper;

    public IncidentService(IncidentRepository repo, ApplicationEventPublisher events, ObjectMapper mapper) {
        this.repo = repo;
        this.events = events;
        this.mapper = mapper;
    }

    @Transactional
    public Outcome onAlert(AlertEvent alert) {
        String eventId = alert.eventId();
        if (!repo.insertAlertEvent(eventId, toJson(alert))) {
            log.debug("duplicate delivery {}", eventId);
            return Outcome.DUPLICATE;
        }

        if (alert.resolved()) {
            Instant resolvedAt = alert.endsAt() != null ? alert.endsAt() : Instant.now();
            Optional<UUID> resolved = repo.resolve(alert.fingerprint(), resolvedAt);
            if (resolved.isEmpty()) {
                return Outcome.RESOLVED_NO_INCIDENT;
            }
            repo.linkAlertEvent(eventId, resolved.get());
            events.publishEvent(new IncidentResolved(resolved.get(), alert.service(), alert.alertname()));
            return Outcome.RESOLVED;
        }

        Optional<UUID> open = repo.findOpenId(alert.fingerprint());
        if (open.isPresent()) {
            repo.linkAlertEvent(eventId, open.get());
            return Outcome.ATTACHED;
        }
        Optional<UUID> created = repo.insertOpen(UUID.randomUUID(), alert);
        if (created.isPresent()) {
            repo.linkAlertEvent(eventId, created.get());
            events.publishEvent(new IncidentOpened(created.get(), alert.service(), alert.alertname()));
            return Outcome.OPENED;
        }
        // lost the race to a concurrent consumer: attach to the incident it opened
        UUID winner = repo.findOpenId(alert.fingerprint())
                .orElseThrow(() -> new IllegalStateException("open incident vanished for " + alert.fingerprint()));
        repo.linkAlertEvent(eventId, winner);
        return Outcome.ATTACHED;
    }

    private String toJson(AlertEvent alert) {
        try {
            return mapper.writeValueAsString(alert);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
