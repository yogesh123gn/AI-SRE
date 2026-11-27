package com.aisre.copilot.connectors.loki;

import com.aisre.copilot.connectors.LogSource;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/** Exposes package-private parsing to tests in other packages. */
public final class LokiTestAccess {
    private LokiTestAccess() {}

    public static List<LogSource.LogLine> parse(JsonNode body) {
        return LokiLogSource.parse(body);
    }
}
