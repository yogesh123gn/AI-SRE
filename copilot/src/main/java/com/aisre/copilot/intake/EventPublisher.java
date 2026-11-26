package com.aisre.copilot.intake;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Publishes webhook events to Kafka as JSON and waits for the broker's ack, so a webhook only
 * returns 2xx once the events are durable. If Kafka is down the sender gets a 503 and retries.
 */
@Component
public class EventPublisher {

    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper mapper;

    public EventPublisher(KafkaTemplate<String, String> kafka, ObjectMapper mapper) {
        this.kafka = kafka;
        this.mapper = mapper;
    }

    public <T> void publish(String topic, List<T> events, Function<T, String> key) {
        try {
            CompletableFuture<?>[] sends = new CompletableFuture<?>[events.size()];
            for (int i = 0; i < events.size(); i++) {
                T event = events.get(i);
                CompletableFuture<SendResult<String, String>> send =
                        kafka.send(topic, key.apply(event), mapper.writeValueAsString(event));
                sends[i] = send;
            }
            CompletableFuture.allOf(sends).get(10, TimeUnit.SECONDS);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("could not serialize event", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "interrupted while publishing", e);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "event bus unavailable", e);
        }
    }
}
