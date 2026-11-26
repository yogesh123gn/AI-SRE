package com.aisre.copilot.connectors;

import java.util.List;

/** Turns an alerting tool's webhook payload into {@link AlertEvent}s. Selected by {@code copilot.alert-source.type}. */
public interface AlertSource {

    String type();

    /** @throws InvalidPayloadException if the body is not a valid payload for this source */
    List<AlertEvent> parse(String body);
}
