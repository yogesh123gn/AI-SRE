package com.aisre.copilot.changes;

import com.aisre.copilot.config.KafkaConfig;
import com.aisre.copilot.connectors.ChangeEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class ChangeConsumer {

    private static final Logger log = LoggerFactory.getLogger(ChangeConsumer.class);

    private final ObjectMapper mapper;
    private final ChangeRepository changes;

    public ChangeConsumer(ObjectMapper mapper, ChangeRepository changes) {
        this.mapper = mapper;
        this.changes = changes;
    }

    @KafkaListener(id = "change-consumer", topics = KafkaConfig.CHANGE_EVENTS, groupId = "copilot-changes")
    public void onMessage(String value) throws JsonProcessingException {
        ChangeEvent change = mapper.readValue(value, ChangeEvent.class);
        if (change == null || change.id() == null || change.service() == null || change.ts() == null) {
            throw new IllegalArgumentException("incomplete change event: " + value);
        }
        if (changes.insert(change)) {
            log.info("change recorded: {} {} - {}", change.service(), change.type(), change.description());
        }
    }
}
