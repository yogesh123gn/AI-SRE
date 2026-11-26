package com.aisre.copilot;

import com.aisre.copilot.connectors.AlertEvent;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** Test data builders. */
public final class Alerts {

    private Alerts() {}

    /** Alertmanager v4 webhook body with one alert. */
    public static String alertmanagerPayload(String fingerprint, String status, String service, Instant startsAt) {
        String endsAt = AlertEvent.RESOLVED.equals(status) ? startsAt.plusSeconds(300).toString() : "0001-01-01T00:00:00Z";
        return """
                {
                  "version": "4",
                  "status": "%s",
                  "receiver": "copilot",
                  "groupLabels": {"alertname": "HighErrorRate"},
                  "alerts": [{
                    "status": "%s",
                    "labels": {"alertname": "HighErrorRate", "service": "%s", "application": "%s", "severity": "page"},
                    "annotations": {"summary": "5xx rate above 5%% on %s"},
                    "startsAt": "%s",
                    "endsAt": "%s",
                    "generatorURL": "http://prometheus:9090/graph",
                    "fingerprint": "%s"
                  }]
                }""".formatted(status, status, service, service, service, startsAt, endsAt, fingerprint);
    }

    public static AlertEvent firing(String fingerprint, String service, Instant startsAt) {
        return new AlertEvent(fingerprint, AlertEvent.FIRING, "HighErrorRate", service, "page", "test", startsAt, null);
    }

    public static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS);
    }
}
