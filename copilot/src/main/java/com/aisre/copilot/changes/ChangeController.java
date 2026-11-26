package com.aisre.copilot.changes;

import com.aisre.copilot.config.KafkaConfig;
import com.aisre.copilot.connectors.ChangeEvent;
import com.aisre.copilot.connectors.ChangeSource;
import com.aisre.copilot.intake.EventPublisher;
import com.aisre.copilot.intake.WebhookAuth;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** Records deploy/config changes (e.g. from deploy.sh or a CI pipeline) via the change-events topic. */
@RestController
public class ChangeController {

    private static final Logger log = LoggerFactory.getLogger(ChangeController.class);

    private final ChangeSource changeSource;
    private final WebhookAuth auth;
    private final EventPublisher publisher;

    public ChangeController(ChangeSource changeSource, WebhookAuth auth, EventPublisher publisher) {
        this.changeSource = changeSource;
        this.auth = auth;
        this.publisher = publisher;
    }

    @PostMapping("/api/changes")
    public ResponseEntity<Map<String, Object>> record(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody String body) {
        auth.check(authorization);
        List<ChangeEvent> changes = changeSource.parse(body);
        publisher.publish(KafkaConfig.CHANGE_EVENTS, changes, ChangeEvent::service);
        log.info("accepted {} change(s)", changes.size());
        return ResponseEntity.accepted().body(Map.of("accepted", changes.size(),
                "ids", changes.stream().map(ChangeEvent::id).toList()));
    }
}
