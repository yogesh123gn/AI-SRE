package com.aisre.copilot.connectors;

import java.util.List;

/** Turns a CI/CD or config tool's payload into {@link ChangeEvent}s. Selected by {@code copilot.change-source.type}. */
public interface ChangeSource {

    String type();

    /** @throws InvalidPayloadException if the body is not a valid payload for this source */
    List<ChangeEvent> parse(String body);
}
