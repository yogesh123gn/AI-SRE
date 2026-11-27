package com.aisre.copilot.connectors.alertmanager;

import com.aisre.copilot.Alerts;
import com.aisre.copilot.config.CopilotProperties;
import com.aisre.copilot.connectors.AlertEvent;
import com.aisre.copilot.connectors.InvalidPayloadException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AlertmanagerAlertSourceTest {

    private final AlertmanagerAlertSource source = sourceWithServiceLabel("service");

    private static AlertmanagerAlertSource sourceWithServiceLabel(String label) {
        var props = new CopilotProperties(new CopilotProperties.AlertSource("alertmanager", label, "s"),
                null, null, null, null, null, null, null, Map.of());
        return new AlertmanagerAlertSource(new ObjectMapper().registerModule(new JavaTimeModule()), props);
    }

    @Test
    void mapsFiringAlert() {
        Instant startsAt = Instant.parse("2026-11-26T16:34:40.123Z");
        List<AlertEvent> events = source.parse(Alerts.alertmanagerPayload("fp1", "firing", "payments-service", startsAt));

        assertThat(events).containsExactly(new AlertEvent("fp1", "firing", "HighErrorRate", "payments-service",
                "page", "5xx rate above 5% on payments-service", startsAt, null));
    }

    @Test
    void mapsResolvedAlertWithEndTime() {
        Instant startsAt = Instant.parse("2026-11-26T16:34:40Z");
        AlertEvent event = source.parse(Alerts.alertmanagerPayload("fp1", "resolved", "payments-service", startsAt)).getFirst();

        assertThat(event.resolved()).isTrue();
        assertThat(event.endsAt()).isEqualTo(startsAt.plusSeconds(300));
    }

    @Test
    void fallsBackToApplicationLabelWhenConfiguredLabelIsMissing() {
        AlertEvent event = sourceWithServiceLabel("team_service")
                .parse(Alerts.alertmanagerPayload("fp1", "firing", "orders-service", Instant.now())).getFirst();

        assertThat(event.service()).isEqualTo("orders-service");
    }

    @Test
    void rejectsMalformedPayloads() {
        assertThatThrownBy(() -> source.parse("{not json")).isInstanceOf(InvalidPayloadException.class);
        assertThatThrownBy(() -> source.parse("{\"status\":\"firing\"}")).isInstanceOf(InvalidPayloadException.class);
        assertThatThrownBy(() -> source.parse("{\"alerts\":[{\"status\":\"firing\",\"labels\":{}}]}"))
                .isInstanceOf(InvalidPayloadException.class);
    }

    @Test
    void eventIdDiffersBetweenFiringAndResolved() {
        Instant t = Instant.now();
        AlertEvent firing = source.parse(Alerts.alertmanagerPayload("fp1", "firing", "x", t)).getFirst();
        AlertEvent resolved = source.parse(Alerts.alertmanagerPayload("fp1", "resolved", "x", t)).getFirst();

        assertThat(firing.eventId()).isNotEqualTo(resolved.eventId());
    }
}
