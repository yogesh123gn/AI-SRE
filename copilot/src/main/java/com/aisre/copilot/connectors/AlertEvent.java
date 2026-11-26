package com.aisre.copilot.connectors;

import java.time.Instant;

/** Common alert shape every {@link AlertSource} maps its payload to. {@code status} is "firing" or "resolved". */
public record AlertEvent(String fingerprint, String status, String alertname, String service,
                         String severity, String summary, Instant startsAt, Instant endsAt) {

    public static final String FIRING = "firing";
    public static final String RESOLVED = "resolved";

    public boolean resolved() {
        return RESOLVED.equals(status);
    }

    /** Natural key of one delivery: Alertmanager re-sends the same alert with the same values. */
    public String eventId() {
        return fingerprint + "|" + startsAt + "|" + status;
    }
}
