package com.aisre.copilot.intake;

import com.aisre.copilot.config.KafkaConfig;
import com.aisre.copilot.connectors.AlertEvent;
import com.aisre.copilot.connectors.AlertSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

/** Webhook → configured {@link AlertSource} → Kafka {@code alerts} topic, keyed by service. */
@RestController
public class AlertWebhookController {

    private static final Logger log = LoggerFactory.getLogger(AlertWebhookController.class);

    private final AlertSource alertSource;
    private final WebhookAuth auth;
    private final EventPublisher publisher;

    public AlertWebhookController(AlertSource alertSource, WebhookAuth auth, EventPublisher publisher) {
        this.alertSource = alertSource;
        this.auth = auth;
        this.publisher = publisher;
    }

    @PostMapping("/api/alerts/{type}")
    public ResponseEntity<Map<String, Object>> receive(@PathVariable String type,
                                                       @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                                                       @RequestBody String body) {
        if (!alertSource.type().equals(type)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "alert source '" + type + "' is not configured");
        }
        auth.check(authorization);
        List<AlertEvent> events = alertSource.parse(body);
        publisher.publish(KafkaConfig.ALERTS, events, AlertEvent::service);
        log.info("accepted {} alert(s) from {}", events.size(), type);
        return ResponseEntity.accepted().body(Map.of("accepted", events.size()));
    }
}
