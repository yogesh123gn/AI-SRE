package com.aisre.copilot.intake;

import com.aisre.copilot.config.KafkaConfig;
import com.aisre.copilot.connectors.AlertEvent;
import com.aisre.copilot.incident.IncidentService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Consumes the {@code alerts} topic. Bad records end up in {@code alerts.DLT} via the error handler. */
@Component
public class AlertConsumer {

    private final ObjectMapper mapper;
    private final IncidentService incidents;

    public AlertConsumer(ObjectMapper mapper, IncidentService incidents) {
        this.mapper = mapper;
        this.incidents = incidents;
    }

    @KafkaListener(id = "alert-consumer", topics = KafkaConfig.ALERTS, groupId = "copilot-incidents")
    public void onMessage(String value) throws JsonProcessingException {
        AlertEvent event = mapper.readValue(value, AlertEvent.class);
        if (event == null || event.fingerprint() == null || event.status() == null
                || event.alertname() == null || event.service() == null || event.startsAt() == null) {
            throw new IllegalArgumentException("incomplete alert event: " + value);
        }
        incidents.onAlert(event);
    }
}
