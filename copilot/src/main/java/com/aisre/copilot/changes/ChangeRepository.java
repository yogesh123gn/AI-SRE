package com.aisre.copilot.changes;

import com.aisre.copilot.connectors.ChangeEvent;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;

@Repository
public class ChangeRepository {

    private final JdbcClient jdbc;

    public ChangeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return false if the change was already stored (replay or re-send) */
    public boolean insert(ChangeEvent c) {
        return jdbc.sql("INSERT INTO change_event(id, service, type, description, ts) VALUES (?,?,?,?,?) "
                        + "ON CONFLICT (id) DO NOTHING")
                .params(c.id(), c.service(), c.type(), c.description(), Timestamp.from(c.ts()))
                .update() == 1;
    }

    public List<ChangeEvent> recent(Collection<String> services, Instant from, Instant to) {
        if (services.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT id, service, type, description, ts FROM change_event "
                        + "WHERE service IN (:services) AND ts BETWEEN :from AND :to ORDER BY ts DESC")
                .param("services", services)
                .param("from", Timestamp.from(from))
                .param("to", Timestamp.from(to))
                .query((rs, n) -> new ChangeEvent(rs.getString("id"), rs.getString("service"), rs.getString("type"),
                        rs.getString("description"), rs.getTimestamp("ts").toInstant()))
                .list();
    }
}
