package com.aisre.copilot.connectors.alertmanager;

import com.aisre.copilot.config.CopilotProperties;
import com.aisre.copilot.connectors.AlertEvent;
import com.aisre.copilot.connectors.AlertSource;
import com.aisre.copilot.connectors.InvalidPayloadException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;

/** Prometheus Alertmanager webhook (payload version 4). */
@Component
@ConditionalOnProperty(name = "copilot.alert-source.type", havingValue = "alertmanager", matchIfMissing = true)
public class AlertmanagerAlertSource implements AlertSource {

    /** Alertmanager sends this zero time as endsAt for alerts that are still firing. */
    private static final Instant ZERO_TIME = Instant.parse("0001-01-01T00:00:00Z");
    private static final List<String> FALLBACK_SERVICE_LABELS = List.of("application", "app", "job");

    private final ObjectMapper mapper;
    private final String serviceLabel;

    public AlertmanagerAlertSource(ObjectMapper mapper, CopilotProperties props) {
        this.mapper = mapper;
        this.serviceLabel = props.alertSource().serviceLabel();
    }

    @Override
    public String type() {
        return "alertmanager";
    }

    @Override
    public List<AlertEvent> parse(String body) {
        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (JsonProcessingException e) {
            throw new InvalidPayloadException("body is not valid JSON", e);
        }
        if (root == null || !root.path("alerts").isArray()) {
            throw new InvalidPayloadException("missing 'alerts' array");
        }
        List<AlertEvent> events = new ArrayList<>();
        for (JsonNode alert : root.path("alerts")) {
            events.add(toEvent(alert));
        }
        return events;
    }

    private AlertEvent toEvent(JsonNode alert) {
        JsonNode labels = alert.path("labels");
        String alertname = text(labels, "alertname");
        if (alertname == null) {
            throw new InvalidPayloadException("alert without labels.alertname");
        }
        String status = text(alert, "status");
        if (!AlertEvent.FIRING.equals(status) && !AlertEvent.RESOLVED.equals(status)) {
            throw new InvalidPayloadException("alert status must be firing or resolved, was " + status);
        }
        Instant startsAt = time(alert, "startsAt");
        if (startsAt == null) {
            throw new InvalidPayloadException("alert without startsAt");
        }
        Instant endsAt = time(alert, "endsAt");
        if (ZERO_TIME.equals(endsAt)) {
            endsAt = null;
        }
        String fingerprint = text(alert, "fingerprint");
        if (fingerprint == null) {
            fingerprint = labelHash(labels);
        }
        return new AlertEvent(fingerprint, status, alertname, service(labels), text(labels, "severity"),
                text(alert.path("annotations"), "summary"), startsAt, endsAt);
    }

    private String service(JsonNode labels) {
        String service = text(labels, serviceLabel);
        for (int i = 0; service == null && i < FALLBACK_SERVICE_LABELS.size(); i++) {
            service = text(labels, FALLBACK_SERVICE_LABELS.get(i));
        }
        return service == null ? "unknown" : service;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() || value.asText().isBlank() ? null : value.asText();
    }

    private static Instant time(JsonNode node, String field) {
        String value = text(node, field);
        if (value == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException e) {
            throw new InvalidPayloadException("invalid timestamp in " + field + ": " + value, e);
        }
    }

    private static String labelHash(JsonNode labels) {
        var sorted = new TreeMap<String, String>();
        labels.fields().forEachRemaining(e -> sorted.put(e.getKey(), e.getValue().asText()));
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(sorted.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
