package com.aisre.copilot.knowledge;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/** Direct SQL on Spring AI's vector_store table for bookkeeping the VectorStore API does not offer. */
@Repository
public class KnowledgeRepository {

    /** What is stored for one knowledge source (e.g. one runbook file). */
    public record StoredSource(String source, String hash, String embeddingModel, String status, double score) {}

    /** Feedback state of one knowledge source. {@code status} is ACTIVE or QUARANTINED. */
    public record SourceStatus(String kind, String source, String title, String status, double score, int chunks) {}

    private static final String STATUS_COLUMNS = """
            metadata->>'kind' AS kind, metadata->>'source' AS source, max(metadata->>'title') AS title,
            max(metadata->>'status') AS status, max(COALESCE((metadata->>'score')::float8, 0)) AS score,
            count(*) AS chunks""";

    private final JdbcClient jdbc;

    public KnowledgeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, StoredSource> sourcesOfKind(String kind) {
        return jdbc.sql("""
                        SELECT DISTINCT ON (metadata->>'source')
                               metadata->>'source' AS source, metadata->>'hash' AS hash,
                               metadata->>'embeddingModel' AS model, metadata->>'status' AS status,
                               COALESCE((metadata->>'score')::float8, 0) AS score
                        FROM vector_store WHERE metadata->>'kind' = ?
                        ORDER BY metadata->>'source'""")
                .param(kind)
                .query((rs, n) -> new StoredSource(rs.getString("source"), rs.getString("hash"), rs.getString("model"),
                        rs.getString("status"), rs.getDouble("score")))
                .list().stream()
                .collect(Collectors.toMap(StoredSource::source, s -> s));
    }

    public int deleteSource(String kind, String source) {
        return jdbc.sql("DELETE FROM vector_store WHERE metadata->>'kind' = ? AND metadata->>'source' = ?")
                .params(kind, source)
                .update();
    }

    public int deleteSourcesNotIn(String kind, List<String> keep) {
        if (keep.isEmpty()) {
            return jdbc.sql("DELETE FROM vector_store WHERE metadata->>'kind' = ?").param(kind).update();
        }
        return jdbc.sql("DELETE FROM vector_store WHERE metadata->>'kind' = :kind AND NOT (metadata->>'source' IN (:keep))")
                .param("kind", kind)
                .param("keep", keep)
                .update();
    }

    /** Full text of a stored source, sections in their original order. */
    public String fullText(String kind, String source) {
        List<String> sections = jdbc.sql("""
                        SELECT content FROM vector_store WHERE metadata->>'kind' = ? AND metadata->>'source' = ?
                        ORDER BY COALESCE((metadata->>'position')::int, 0)""")
                .params(kind, source)
                .query(String.class)
                .list();
        return String.join("\n\n", sections);
    }

    /** Body of one section (without the "Runbook:/Section:" header), or null. */
    public String section(String kind, String source, String heading) {
        return jdbc.sql("""
                        SELECT content FROM vector_store WHERE metadata->>'kind' = ? AND metadata->>'source' = ?
                          AND metadata->>'section' = ? LIMIT 1""")
                .params(kind, source, heading)
                .query(String.class)
                .optional()
                .map(c -> c.replaceFirst("^Runbook: [^\\n]*\\nSection: [^\\n]*\\n", ""))
                .orElse(null);
    }

    // --- feedback memory -----------------------------------------------------------------------------------

    /**
     * Adds {@code delta} to the score of every chunk of a source and sets its status from the new score
     * (QUARANTINED at or below {@code quarantineScore}, else ACTIVE). Atomic per source, so concurrent votes add up.
     */
    public Optional<SourceStatus> adjustScore(String kind, String source, double delta, double quarantineScore) {
        int updated = jdbc.sql("""
                        UPDATE vector_store SET metadata = jsonb_set(jsonb_set(metadata,
                              '{score}', to_jsonb(COALESCE((metadata->>'score')::float8, 0) + :delta)),
                              '{status}', to_jsonb(CASE WHEN COALESCE((metadata->>'score')::float8, 0) + :delta <= :quarantine
                                                        THEN 'QUARANTINED' ELSE 'ACTIVE' END))
                        WHERE metadata->>'kind' = :kind AND metadata->>'source' = :source""")
                .param("delta", delta)
                .param("quarantine", quarantineScore)
                .param("kind", kind)
                .param("source", source)
                .update();
        return updated == 0 ? Optional.empty() : status(kind, source);
    }

    /** Puts a quarantined (or any) source back into retrieval with a clean score. */
    public Optional<SourceStatus> activate(String kind, String source) {
        int updated = jdbc.sql("""
                        UPDATE vector_store SET metadata = metadata || jsonb_build_object('status', 'ACTIVE', 'score', 0)
                        WHERE metadata->>'kind' = ? AND metadata->>'source' = ?""")
                .params(kind, source)
                .update();
        return updated == 0 ? Optional.empty() : status(kind, source);
    }

    public Optional<SourceStatus> status(String kind, String source) {
        return jdbc.sql("SELECT " + STATUS_COLUMNS + """
                         FROM vector_store WHERE metadata->>'kind' = ? AND metadata->>'source' = ?
                        GROUP BY 1, 2""")
                .params(kind, source)
                .query(KnowledgeRepository::mapStatus)
                .optional();
    }

    /** Every source, worst score first; optionally only one status. */
    public List<SourceStatus> sources(String status) {
        return jdbc.sql("SELECT " + STATUS_COLUMNS + """
                         FROM vector_store GROUP BY 1, 2
                        HAVING CAST(? AS TEXT) IS NULL OR max(metadata->>'status') = ?
                        ORDER BY score, kind, source""")
                .params(status, status)
                .query(KnowledgeRepository::mapStatus)
                .list();
    }

    private static SourceStatus mapStatus(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new SourceStatus(rs.getString("kind"), rs.getString("source"), rs.getString("title"),
                rs.getString("status"), rs.getDouble("score"), rs.getInt("chunks"));
    }
}
