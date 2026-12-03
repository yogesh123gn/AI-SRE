package com.aisre.copilot.feedback;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class FeedbackRepository {

    public record Feedback(UUID id, UUID incidentId, int hypothesisIndex, boolean correct, String actualRootCause,
                           Instant createdAt, Instant updatedAt) {}

    private final JdbcClient jdbc;

    public FeedbackRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Records a vote and returns the previous one for this hypothesis (empty if none). Must run in a transaction:
     * the existing row is locked so two concurrent votes on the same hypothesis are applied one after the other.
     */
    public Optional<Boolean> upsert(UUID incidentId, int hypothesisIndex, boolean correct, String actualRootCause) {
        Optional<Boolean> previous = lockExisting(incidentId, hypothesisIndex);
        if (previous.isEmpty()) {
            int inserted = jdbc.sql("""
                            INSERT INTO feedback(id, incident_id, hypothesis_index, correct, actual_root_cause)
                            VALUES (?, ?, ?, ?, ?)
                            ON CONFLICT (incident_id, hypothesis_index) DO NOTHING""")
                    .params(UUID.randomUUID(), incidentId, hypothesisIndex, correct, actualRootCause)
                    .update();
            if (inserted == 1) {
                return Optional.empty();
            }
            previous = lockExisting(incidentId, hypothesisIndex); // lost a race with a concurrent first vote
        }
        jdbc.sql("""
                        UPDATE feedback SET correct = ?, actual_root_cause = COALESCE(?, actual_root_cause), updated_at = now()
                        WHERE incident_id = ? AND hypothesis_index = ?""")
                .params(correct, actualRootCause, incidentId, hypothesisIndex)
                .update();
        return previous;
    }

    public List<Feedback> list(UUID incidentId) {
        return jdbc.sql("""
                        SELECT id, incident_id, hypothesis_index, correct, actual_root_cause, created_at, updated_at
                        FROM feedback WHERE incident_id = ? ORDER BY hypothesis_index""")
                .param(incidentId)
                .query((rs, n) -> new Feedback(rs.getObject("id", UUID.class), rs.getObject("incident_id", UUID.class),
                        rs.getInt("hypothesis_index"), rs.getBoolean("correct"), rs.getString("actual_root_cause"),
                        rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant()))
                .list();
    }

    private Optional<Boolean> lockExisting(UUID incidentId, int hypothesisIndex) {
        return jdbc.sql("SELECT correct FROM feedback WHERE incident_id = ? AND hypothesis_index = ? FOR UPDATE")
                .params(incidentId, hypothesisIndex)
                .query(Boolean.class)
                .optional();
    }
}
