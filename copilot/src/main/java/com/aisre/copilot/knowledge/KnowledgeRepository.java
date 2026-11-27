package com.aisre.copilot.knowledge;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Direct SQL on Spring AI's vector_store table for bookkeeping the VectorStore API does not offer. */
@Repository
public class KnowledgeRepository {

    /** What is stored for one knowledge source (e.g. one runbook file). */
    public record StoredSource(String source, String hash, String embeddingModel, String status, double score) {}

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
}
