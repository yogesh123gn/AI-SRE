package com.aisre.copilot.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

@Configuration
public class KafkaConfig {

    public static final String ALERTS = "alerts";
    public static final String CHANGE_EVENTS = "change-events";
    public static final String DLT_SUFFIX = ".DLT";

    // DLT topics have the same partition count: the recoverer keeps the original partition.
    @Bean
    NewTopic alertsTopic() {
        return TopicBuilder.name(ALERTS).partitions(3).replicas(1).build();
    }

    @Bean
    NewTopic alertsDltTopic() {
        return TopicBuilder.name(ALERTS + DLT_SUFFIX).partitions(3).replicas(1).build();
    }

    @Bean
    NewTopic changeEventsTopic() {
        return TopicBuilder.name(CHANGE_EVENTS).partitions(3).replicas(1).build();
    }

    @Bean
    NewTopic changeEventsDltTopic() {
        return TopicBuilder.name(CHANGE_EVENTS + DLT_SUFFIX).partitions(3).replicas(1).build();
    }

    /**
     * Transient failures (e.g. the database) are retried twice, then the record goes to {@code <topic>.DLT}
     * and the consumer moves on. Payloads that can never succeed skip the retries.
     */
    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template) {
        var recoverer = new DeadLetterPublishingRecoverer(template,
                (record, ex) -> new TopicPartition(record.topic() + DLT_SUFFIX, record.partition()));
        var handler = new DefaultErrorHandler(recoverer, new FixedBackOff(500L, 2));
        handler.addNotRetryableExceptions(JsonProcessingException.class, IllegalArgumentException.class);
        return handler;
    }
}
