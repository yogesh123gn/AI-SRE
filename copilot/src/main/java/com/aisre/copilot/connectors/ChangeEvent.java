package com.aisre.copilot.connectors;

import java.time.Instant;

/** A deploy, config or feature-flag change. Recent changes are prime suspects during diagnosis. */
public record ChangeEvent(String id, String service, String type, String description, Instant ts) {}
