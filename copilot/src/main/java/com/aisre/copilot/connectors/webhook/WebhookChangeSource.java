package com.aisre.copilot.connectors.webhook;

import com.aisre.copilot.connectors.ChangeEvent;
import com.aisre.copilot.connectors.ChangeSource;
import com.aisre.copilot.connectors.InvalidPayloadException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Generic change webhook: a JSON object or array of objects with id (optional), service, type,
 * description and ts (optional). A missing id is generated here, before Kafka, so replaying the
 * topic stays idempotent.
 */
@Component
@ConditionalOnProperty(name = "copilot.change-source.type", havingValue = "webhook", matchIfMissing = true)
public class WebhookChangeSource implements ChangeSource {

    private final ObjectMapper mapper;

    public WebhookChangeSource(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public String type() {
        return "webhook";
    }

    @Override
    public List<ChangeEvent> parse(String body) {
        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (JsonProcessingException e) {
            throw new InvalidPayloadException("body is not valid JSON", e);
        }
        if (root == null || !(root.isObject() || root.isArray())) {
            throw new InvalidPayloadException("expected a JSON object or array");
        }
        List<ChangeEvent> events = new ArrayList<>();
        for (JsonNode node : root.isArray() ? root : List.of(root)) {
            events.add(toEvent(node));
        }
        return events;
    }

    private ChangeEvent toEvent(JsonNode node) {
        String service = node.path("service").asText("");
        if (service.isBlank()) {
            throw new InvalidPayloadException("change without service");
        }
        String id = node.path("id").asText("");
        Instant ts = Instant.now();
        if (node.hasNonNull("ts")) {
            try {
                ts = OffsetDateTime.parse(node.get("ts").asText()).toInstant();
            } catch (DateTimeParseException e) {
                throw new InvalidPayloadException("invalid ts: " + node.get("ts").asText(), e);
            }
        }
        return new ChangeEvent(id.isBlank() ? UUID.randomUUID().toString() : id,
                service, node.path("type").asText("deploy"), node.path("description").asText(""), ts);
    }
}
