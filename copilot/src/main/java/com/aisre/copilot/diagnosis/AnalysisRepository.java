package com.aisre.copilot.diagnosis;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public class AnalysisRepository {

    public enum Source { LLM, CACHE, FALLBACK }

    public record Analysis(UUID id, UUID incidentId, String source, String investigationJson, String verificationJson,
                           String topRootCause, Float topConfidence, String model, Integer latencyMs, Instant createdAt) {}

    private final JdbcClient jdbc;

    public AnalysisRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** One analysis per incident (unique incident_id): a second insert for the same incident is a no-op. */
    public boolean insert(UUID incidentId, Source source, String investigationJson, String verificationJson,
                          String topRootCause, Double topConfidence, String model, long latencyMs) {
        return jdbc.sql("""
                        INSERT INTO analysis(id, incident_id, source, investigation, verification, top_root_cause,
                                             top_confidence, model, latency_ms)
                        VALUES (?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?)
                        ON CONFLICT (incident_id) DO NOTHING""")
                .params(UUID.randomUUID(), incidentId, source.name(), investigationJson, verificationJson, topRootCause,
                        topConfidence == null ? null : topConfidence.floatValue(), model, (int) latencyMs)
                .update() == 1;
    }

    public Optional<Analysis> find(UUID incidentId) {
        return jdbc.sql("""
                        SELECT id, incident_id, source, investigation::text AS inv, verification::text AS ver,
                               top_root_cause, top_confidence, model, latency_ms, created_at
                        FROM analysis WHERE incident_id = ?""")
                .param(incidentId)
                .query((rs, n) -> new Analysis(rs.getObject("id", UUID.class), rs.getObject("incident_id", UUID.class),
                        rs.getString("source"), rs.getString("inv"), rs.getString("ver"), rs.getString("top_root_cause"),
                        (Float) rs.getObject("top_confidence", Float.class), rs.getString("model"),
                        (Integer) rs.getObject("latency_ms", Integer.class), rs.getTimestamp("created_at").toInstant()))
                .optional();
    }

    public int delete(UUID incidentId) {
        return jdbc.sql("DELETE FROM analysis WHERE incident_id = ?").param(incidentId).update();
    }
}
