package com.aisre.copilot;

import com.aisre.copilot.config.KafkaConfig;
import com.aisre.copilot.connectors.AlertEvent;
import com.aisre.copilot.incident.IncidentService;
import com.aisre.copilot.incident.IncidentService.Outcome;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.ListOffsetsResult;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** The failure-handling table from the design doc, rows 1–4: re-sends, replays, races, bad payloads. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "copilot.alert-source.secret=test-secret")
@Import(TestcontainersConfig.class)
class IncidentIntakeIntegrationTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    @Autowired TestRestTemplate http;
    @Autowired JdbcClient jdbc;
    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired KafkaAdmin kafkaAdmin;
    @Autowired ConsumerFactory<String, String> consumerFactory;
    @Autowired KafkaListenerEndpointRegistry listeners;
    @Autowired IncidentService incidentService;
    @Autowired ObjectMapper mapper;

    // --- row 1: Alertmanager re-sends an alert ---------------------------------------------------------------

    @Test
    void sameAlertPostedThreeTimesCreatesOneIncidentAndResolveClosesIt() {
        String fp = uniqueFingerprint();
        Instant startsAt = Alerts.now();
        String firing = Alerts.alertmanagerPayload(fp, "firing", "payments-service", startsAt);

        for (int i = 0; i < 3; i++) {
            assertThat(postAlert(firing, "test-secret").getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        }
        // same service key => same partition => processed after the three firing deliveries
        postAlert(Alerts.alertmanagerPayload(fp, "resolved", "payments-service", startsAt), "test-secret");

        await().atMost(TIMEOUT).until(() -> "RESOLVED".equals(incidentStatus(fp)));
        assertThat(incidentCount(fp)).isEqualTo(1);
        assertThat(alertEventCount(fp)).isEqualTo(2); // one firing + one resolved
    }

    @Test
    void refiringAfterResolveOpensANewIncident() {
        String fp = uniqueFingerprint();
        Instant first = Alerts.now().minusSeconds(600);
        assertThat(incidentService.onAlert(Alerts.firing(fp, "orders-service", first))).isEqualTo(Outcome.OPENED);
        assertThat(incidentService.onAlert(resolved(Alerts.firing(fp, "orders-service", first)))).isEqualTo(Outcome.RESOLVED);
        assertThat(incidentService.onAlert(Alerts.firing(fp, "orders-service", Alerts.now()))).isEqualTo(Outcome.OPENED);

        assertThat(incidentCount(fp)).isEqualTo(2);
    }

    // --- row 2: Kafka redelivery or topic replay ---------------------------------------------------------------

    @Test
    void replayingTheAlertsTopicFromOffsetZeroChangesNothing() throws Exception {
        String fp = uniqueFingerprint();
        postAlert(Alerts.alertmanagerPayload(fp, "firing", "inventory-service", Alerts.now()), "test-secret");
        await().atMost(TIMEOUT).until(() -> incidentCount(fp) == 1);
        awaitConsumerCaughtUp();
        long incidentsBefore = count("incident");
        long eventsBefore = count("alert_event");

        MessageListenerContainer container = listeners.getListenerContainer("alert-consumer");
        container.stop();
        try (AdminClient admin = AdminClient.create(kafkaAdmin.getConfigurationProperties())) {
            Map<TopicPartition, OffsetAndMetadata> zero = alertPartitions(admin).stream()
                    .collect(Collectors.toMap(Function.identity(), tp -> new OffsetAndMetadata(0)));
            await().atMost(TIMEOUT).ignoreExceptions().until(() -> {
                admin.alterConsumerGroupOffsets("copilot-incidents", zero).all().get();
                return true;
            });
        }
        container.start();
        awaitConsumerCaughtUp();

        assertThat(count("incident")).isEqualTo(incidentsBefore);
        assertThat(count("alert_event")).isEqualTo(eventsBefore);
    }

    // --- row 3: two consumers open the same incident -------------------------------------------------------------

    @Test
    void concurrentAlertsForTheSameFingerprintOpenOneIncident() throws Exception {
        String fp = uniqueFingerprint();
        Instant base = Alerts.now();
        int threads = 8;
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Outcome>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                AlertEvent alert = Alerts.firing(fp, "payments-service", base.plusMillis(i)); // distinct deliveries
                results.add(pool.submit(() -> {
                    start.await();
                    return incidentService.onAlert(alert);
                }));
            }
            start.countDown();
            List<Outcome> outcomes = new ArrayList<>();
            for (Future<Outcome> f : results) {
                outcomes.add(f.get());
            }
            assertThat(outcomes).filteredOn(o -> o == Outcome.OPENED).hasSize(1);
            assertThat(outcomes).filteredOn(o -> o == Outcome.ATTACHED).hasSize(threads - 1);
        }
        assertThat(incidentCount(fp)).isEqualTo(1);
        assertThat(alertEventCount(fp)).isEqualTo(threads);
    }

    @Test
    void identicalConcurrentDeliveriesAreRecordedOnce() throws Exception {
        String fp = uniqueFingerprint();
        AlertEvent alert = Alerts.firing(fp, "payments-service", Alerts.now());
        try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Outcome>> results = IntStream.range(0, 4).mapToObj(i -> pool.submit(() -> {
                start.await();
                return incidentService.onAlert(alert);
            })).toList();
            start.countDown();
            List<Outcome> outcomes = new ArrayList<>();
            for (Future<Outcome> f : results) {
                outcomes.add(f.get());
            }
            assertThat(outcomes).containsOnlyOnce(Outcome.OPENED);
            assertThat(outcomes).filteredOn(o -> o == Outcome.DUPLICATE).hasSize(3);
        }
        assertThat(incidentCount(fp)).isEqualTo(1);
    }

    // --- row 4: bad payload -------------------------------------------------------------------------------------

    @Test
    void malformedRecordGoesToDltAndConsumerContinues() {
        String marker = "{not json " + UUID.randomUUID();
        kafka.send(KafkaConfig.ALERTS, "payments-service", marker);
        String fp = uniqueFingerprint();
        kafka.send(KafkaConfig.ALERTS, "payments-service", toJson(Alerts.firing(fp, "payments-service", Alerts.now())));

        await().atMost(TIMEOUT).until(() -> incidentCount(fp) == 1);
        assertThat(readTopic(KafkaConfig.ALERTS + KafkaConfig.DLT_SUFFIX, marker)).isTrue();
    }

    @Test
    void webhookRejectsMalformedBodyBadSecretAndUnknownSource() {
        String valid = Alerts.alertmanagerPayload(uniqueFingerprint(), "firing", "x", Alerts.now());
        assertThat(postAlert("{not json", "test-secret").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(postAlert(valid, "wrong").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(postAlert(valid, null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(http.exchange("/api/alerts/datadog", org.springframework.http.HttpMethod.POST,
                new HttpEntity<>(valid, headers("test-secret")), String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    // --- changes ------------------------------------------------------------------------------------------------

    @Test
    void changeIsStoredOnceAndShownOnTheIncident() {
        String fp = uniqueFingerprint();
        String changeId = "deploy-" + UUID.randomUUID();
        String change = """
                {"id":"%s","service":"payments-service","type":"deploy","description":"payments v2","ts":"%s"}"""
                .formatted(changeId, Alerts.now().minusSeconds(60));
        for (int i = 0; i < 2; i++) {
            ResponseEntity<String> r = http.postForEntity("/api/changes", new HttpEntity<>(change, headers("test-secret")), String.class);
            assertThat(r.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        }
        // orders depends on payments in the service catalog, so the payments deploy is a suspect for orders
        incidentService.onAlert(Alerts.firing(fp, "orders-service", Alerts.now()));
        UUID incidentId = jdbc.sql("SELECT id FROM incident WHERE alert_fingerprint = ?").param(fp).query(UUID.class).single();

        await().atMost(TIMEOUT).until(() ->
                jdbc.sql("SELECT count(*) FROM change_event WHERE id = ?").param(changeId).query(Long.class).single() == 1);
        String detail = http.getForObject("/api/incidents/" + incidentId, String.class);
        assertThat(detail).contains(changeId).contains("payments v2");
    }

    // --- helpers ------------------------------------------------------------------------------------------------

    private ResponseEntity<String> postAlert(String body, String secret) {
        return http.postForEntity("/api/alerts/alertmanager", new HttpEntity<>(body, headers(secret)), String.class);
    }

    private static HttpHeaders headers(String secret) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        if (secret != null) {
            h.setBearerAuth(secret);
        }
        return h;
    }

    private static String uniqueFingerprint() {
        return "fp-" + UUID.randomUUID();
    }

    private static AlertEvent resolved(AlertEvent a) {
        return new AlertEvent(a.fingerprint(), AlertEvent.RESOLVED, a.alertname(), a.service(), a.severity(),
                a.summary(), a.startsAt(), a.startsAt().plusSeconds(120));
    }

    private String toJson(Object o) {
        try {
            return mapper.writeValueAsString(o);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private long incidentCount(String fp) {
        return jdbc.sql("SELECT count(*) FROM incident WHERE alert_fingerprint = ?").param(fp).query(Long.class).single();
    }

    private long alertEventCount(String fp) {
        return jdbc.sql("SELECT count(*) FROM alert_event WHERE id LIKE ?").param(fp + "|%").query(Long.class).single();
    }

    private String incidentStatus(String fp) {
        return jdbc.sql("SELECT status FROM incident WHERE alert_fingerprint = ? ORDER BY started_at DESC LIMIT 1")
                .param(fp).query(String.class).optional().orElse(null);
    }

    private long count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single();
    }

    private List<TopicPartition> alertPartitions(AdminClient admin) throws Exception {
        return admin.describeTopics(List.of(KafkaConfig.ALERTS)).allTopicNames().get().get(KafkaConfig.ALERTS)
                .partitions().stream().map(p -> new TopicPartition(KafkaConfig.ALERTS, p.partition())).toList();
    }

    /** Waits until the incident consumer group has committed up to the end of every alerts partition. */
    private void awaitConsumerCaughtUp() {
        try (AdminClient admin = AdminClient.create(kafkaAdmin.getConfigurationProperties())) {
            await().atMost(TIMEOUT).ignoreExceptions().until(() -> {
                List<TopicPartition> partitions = alertPartitions(admin);
                Map<TopicPartition, ListOffsetsResult.ListOffsetsResultInfo> ends = admin.listOffsets(
                        partitions.stream().collect(Collectors.toMap(Function.identity(), tp -> OffsetSpec.latest())))
                        .all().get();
                Map<TopicPartition, OffsetAndMetadata> committed =
                        admin.listConsumerGroupOffsets("copilot-incidents").partitionsToOffsetAndMetadata().get();
                return partitions.stream().allMatch(tp -> {
                    long end = ends.get(tp).offset();
                    OffsetAndMetadata c = committed.get(tp);
                    return end == 0 || (c != null && c.offset() >= end);
                });
            });
        }
    }

    private boolean readTopic(String topic, String expectedValue) {
        Properties overrides = new Properties();
        overrides.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (Consumer<String, String> consumer =
                     consumerFactory.createConsumer("test-" + UUID.randomUUID(), null, null, overrides)) {
            consumer.subscribe(List.of(topic));
            long deadline = System.currentTimeMillis() + TIMEOUT.toMillis();
            while (System.currentTimeMillis() < deadline) {
                for (var record : consumer.poll(Duration.ofMillis(500))) {
                    if (expectedValue.equals(record.value())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
