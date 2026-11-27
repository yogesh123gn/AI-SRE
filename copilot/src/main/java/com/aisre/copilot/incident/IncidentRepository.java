package com.aisre.copilot.incident;

import com.aisre.copilot.connectors.AlertEvent;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class IncidentRepository {

    public record Incident(UUID id, String service, String alertname, String alertFingerprint, String severity,
                           String status, Instant startedAt, Instant resolvedAt) {}

    public record AlertEventRow(String id, Instant receivedAt) {}

    private static final String INCIDENT_COLUMNS =
            "id, service, alertname, alert_fingerprint, severity, status, started_at, resolved_at";

    private final JdbcClient jdbc;

    public IncidentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return false if this exact delivery was already recorded (re-send or Kafka redelivery) */
    public boolean insertAlertEvent(String eventId, String payloadJson) {
        return jdbc.sql("INSERT INTO alert_event(id, payload) VALUES (?, ?::jsonb) ON CONFLICT (id) DO NOTHING")
                .params(eventId, payloadJson)
                .update() == 1;
    }

    public void linkAlertEvent(String eventId, UUID incidentId) {
        jdbc.sql("UPDATE alert_event SET incident_id = ? WHERE id = ?").params(incidentId, eventId).update();
    }

    public Optional<UUID> findOpenId(String fingerprint) {
        return jdbc.sql("SELECT id FROM incident WHERE alert_fingerprint = ? AND status <> 'RESOLVED'")
                .param(fingerprint)
                .query(UUID.class)
                .optional();
    }

    /**
     * Inserts a new open incident unless one is already open for the fingerprint. The partial unique index
     * makes a concurrent second insert wait for the first and then do nothing.
     */
    public Optional<UUID> insertOpen(UUID id, AlertEvent alert) {
        return jdbc.sql("""
                        INSERT INTO incident(id, service, alertname, alert_fingerprint, severity, status, started_at)
                        VALUES (?, ?, ?, ?, ?, 'OPEN', ?)
                        ON CONFLICT (alert_fingerprint) WHERE status <> 'RESOLVED' DO NOTHING
                        RETURNING id""")
                .params(id, alert.service(), alert.alertname(), alert.fingerprint(), alert.severity(),
                        Timestamp.from(alert.startsAt()))
                .query(UUID.class)
                .optional();
    }

    public Optional<UUID> resolve(String fingerprint, Instant resolvedAt) {
        return jdbc.sql("""
                        UPDATE incident SET status = 'RESOLVED', resolved_at = ?
                        WHERE alert_fingerprint = ? AND status <> 'RESOLVED'
                        RETURNING id""")
                .params(Timestamp.from(resolvedAt), fingerprint)
                .query(UUID.class)
                .optional();
    }

    /** OPEN -> ANALYZING; false if another worker got there first or the incident is no longer open. */
    public boolean markAnalyzing(UUID id) {
        return jdbc.sql("UPDATE incident SET status = 'ANALYZING' WHERE id = ? AND status = 'OPEN'").param(id).update() == 1;
    }

    /** For a forced re-analysis: any unresolved state -> ANALYZING (resolved incidents keep their status). */
    public void markReanalyzing(UUID id) {
        jdbc.sql("UPDATE incident SET status = 'ANALYZING' WHERE id = ? AND status <> 'RESOLVED'").param(id).update();
    }

    public void markAnalyzed(UUID id) {
        jdbc.sql("UPDATE incident SET status = 'ANALYZED' WHERE id = ? AND status = 'ANALYZING'").param(id).update();
    }

    public void saveContext(UUID id, String signature, String contextJson) {
        jdbc.sql("UPDATE incident SET signature = ?, context = ?::jsonb WHERE id = ?").params(signature, contextJson, id).update();
    }

    public Optional<String> contextJson(UUID id) {
        return jdbc.sql("SELECT context::text FROM incident WHERE id = ? AND context IS NOT NULL").param(id)
                .query(String.class).optional();
    }

    /** Summary annotation of the first alert delivery that opened the incident. */
    public String alertSummary(UUID id) {
        return jdbc.sql("SELECT payload->>'summary' FROM alert_event WHERE incident_id = ? ORDER BY received_at LIMIT 1")
                .param(id).query(String.class).optional().orElse(null);
    }

    public List<Incident> list(String status, int limit) {
        return jdbc.sql("SELECT " + INCIDENT_COLUMNS + " FROM incident WHERE (CAST(? AS TEXT) IS NULL OR status = ?) "
                        + "ORDER BY started_at DESC LIMIT ?")
                .params(status, status, limit)
                .query(IncidentRepository::mapIncident)
                .list();
    }

    public Optional<Incident> find(UUID id) {
        return jdbc.sql("SELECT " + INCIDENT_COLUMNS + " FROM incident WHERE id = ?")
                .param(id)
                .query(IncidentRepository::mapIncident)
                .optional();
    }

    public List<AlertEventRow> alertEvents(UUID incidentId) {
        return jdbc.sql("SELECT id, received_at FROM alert_event WHERE incident_id = ? ORDER BY received_at")
                .param(incidentId)
                .query((rs, n) -> new AlertEventRow(rs.getString("id"), rs.getTimestamp("received_at").toInstant()))
                .list();
    }

    private static Incident mapIncident(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        Timestamp resolved = rs.getTimestamp("resolved_at");
        return new Incident(rs.getObject("id", UUID.class), rs.getString("service"), rs.getString("alertname"),
                rs.getString("alert_fingerprint"), rs.getString("severity"), rs.getString("status"),
                rs.getTimestamp("started_at").toInstant(), resolved == null ? null : resolved.toInstant());
    }
}
