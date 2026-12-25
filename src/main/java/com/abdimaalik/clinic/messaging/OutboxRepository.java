package com.abdimaalik.clinic.messaging;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/** MANDATORY: every method must join the caller's transaction, and fails if there is none. */
@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class OutboxRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public OutboxRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public void add(String eventType, Object event) {
        jdbc.update("INSERT INTO outbox_messages (id, event_type, payload) VALUES (?, ?, ?)",
                UUID.randomUUID(), eventType, toJson(event));
    }

    /** SKIP LOCKED lets two copies of the app run a relay without picking up the same rows. */
    public List<OutboxMessage> lockUnsent(int limit) {
        return jdbc.query("""
                SELECT id, event_type, payload FROM outbox_messages
                WHERE sent_at IS NULL
                ORDER BY created_at
                LIMIT ?
                FOR UPDATE SKIP LOCKED
                """,
                (rs, row) -> new OutboxMessage(
                        rs.getObject("id", UUID.class), rs.getString("event_type"), rs.getString("payload")),
                limit);
    }

    public void markSent(UUID id) {
        jdbc.update("UPDATE outbox_messages SET sent_at = now() WHERE id = ?", id);
    }

    private String toJson(Object event) {
        try {
            return objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Could not serialise outbox event", ex);
        }
    }
}
