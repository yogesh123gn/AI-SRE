package com.aisre.copilot.diagnosis;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public class AnalysisRepository {

    public enum Source { LLM, CACHE, FALLBACK }

    public record Analysis(UUID id, UUID incidentId, String source, String investigationJson, String verificationJson,
                           String topRootCause, Float topConfidence, String model, Integer latencyMs, Instant createdAt,
                           UUID cachedFrom) {}

    private static final String COLUMNS = """
            a.id, a.incident_id, a.source, a.investigation::text AS inv, a.verification::text AS ver,
            a.top_root_cause, a.top_confidence, a.model, a.latency_ms, a.created_at, a.cached_from""";

    private static final RowMapper<Analysis> ROW = (rs, n) -> new Analysis(rs.getObject("id", UUID.class),
            rs.getObject("incident_id", UUID.class), rs.getString("source"), rs.getString("inv"), rs.getString("ver"),
            rs.getString("top_root_cause"), (Float) rs.getObject("top_confidence", Float.class), rs.getString("model"),
            (Integer) rs.getObject("latency_ms", Integer.class), rs.getTimestamp("created_at").toInstant(),
            rs.getObject("cached_from", UUID.class));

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
        return jdbc.sql("SELECT " + COLUMNS + " FROM analysis a WHERE a.incident_id = ?")
                .param(incidentId).query(ROW).optional();
    }

    /**
     * Newest LLM analysis (never a CACHE copy or FALLBACK) of another incident with this signature, made within
     * {@code ttl}. Copies are not reused so that an answer never lives longer than ttl after the LLM produced it.
     * An analysis whose top hypothesis was voted wrong, on its own incident or on any copy, is never reused.
     */
    public Optional<Analysis> findReusable(String signature, UUID excludeIncident, Duration ttl) {
        return jdbc.sql("SELECT " + COLUMNS + """
                         FROM analysis a JOIN incident i ON i.id = a.incident_id
                        WHERE i.signature = ? AND i.id <> ? AND a.source = 'LLM'
                          AND a.created_at > now() - make_interval(secs => ?)
                          AND NOT EXISTS (
                                SELECT 1 FROM feedback f
                                WHERE f.hypothesis_index = 0 AND NOT f.correct
                                  AND (f.incident_id = a.incident_id
                                       OR f.incident_id IN (SELECT c.incident_id FROM analysis c
                                                            WHERE c.cached_from = a.incident_id)))
                        ORDER BY a.created_at DESC LIMIT 1""")
                .params(signature, excludeIncident, (double) ttl.toSeconds())
                .query(ROW).optional();
    }

    /** Saves a copy of {@code original} for {@code incidentId} as source CACHE. No-op if it already has one. */
    public boolean insertCopy(UUID incidentId, Analysis original, long latencyMs) {
        return jdbc.sql("""
                        INSERT INTO analysis(id, incident_id, source, investigation, verification, top_root_cause,
                                             top_confidence, model, latency_ms, cached_from)
                        VALUES (?, ?, 'CACHE', ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?)
                        ON CONFLICT (incident_id) DO NOTHING""")
                .params(UUID.randomUUID(), incidentId, original.investigationJson(), original.verificationJson(),
                        original.topRootCause(), original.topConfidence(), original.model(), (int) latencyMs,
                        original.incidentId())
                .update() == 1;
    }

    public int delete(UUID incidentId) {
        return jdbc.sql("DELETE FROM analysis WHERE incident_id = ?").param(incidentId).update();
    }
}
