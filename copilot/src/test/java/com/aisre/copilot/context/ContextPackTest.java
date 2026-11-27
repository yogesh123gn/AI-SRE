package com.aisre.copilot.context;

import com.aisre.copilot.config.CopilotProperties;
import com.aisre.copilot.connectors.ChangeEvent;
import com.aisre.copilot.context.ContextPack.ChangeEvidence;
import com.aisre.copilot.context.ContextPack.LogEvidence;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Regression for the live run where a rolled-back deploy and stale errors from an earlier fault were blamed. */
class ContextPackTest {

    private static final Instant ALERT = Instant.parse("2026-11-26T18:00:00Z");
    private final Redactor redactor = new Redactor(new CopilotProperties(null, null, null, null, null, null, null, null, Map.of()));

    @Test
    void rolledBackDeployIsMarkedSuperseded() {
        List<ChangeEvent> newestFirst = List.of(
                new ChangeEvent("c3", "orders-service", "deploy", "Deployed orders-service v2", ALERT.minusSeconds(60)),
                new ChangeEvent("c2", "payments-service", "deploy", "Deployed payments-service v1", ALERT.minusSeconds(600)),
                new ChangeEvent("c1", "payments-service", "deploy", "Deployed payments-service v2-pool", ALERT.minusSeconds(1200)));

        List<ChangeEvidence> evidence = ContextBuilder.changeEvidence(newestFirst, redactor);

        assertThat(evidence).extracting(ChangeEvidence::supersededBy).containsExactly(null, null, "CH2");
        assertThat(pack(List.of(), evidence).render())
                .contains("[CH3] " + ALERT.minusSeconds(1200) + " payments-service deploy: Deployed payments-service v2-pool (20 min before the alert) -- SUPERSEDED by [CH2]")
                .doesNotContain("v2 (1 min before the alert) -- SUPERSEDED");
    }

    @Test
    void errorsThatStoppedBeforeTheAlertAreFlagged() {
        var stale = new LogEvidence("LOG1", "payments-service", "NullPointerException", 50, ALERT.minusSeconds(540),
                ALERT.minusSeconds(300), "npe");
        var live = new LogEvidence("LOG2", "inventory-service", "ConnectException", 80, ALERT.minusSeconds(90),
                ALERT.plusSeconds(60), "refused");

        String text = pack(List.of(stale, live), List.of()).render();

        assertThat(text).contains("[LOG1] payments-service x50").contains("STOPPED 5 min before this alert started");
        assertThat(text.lines().filter(l -> l.startsWith("- [LOG2]")).findFirst().orElseThrow()).doesNotContain("STOPPED");
        assertThat(pack(List.of(), List.of()).evidenceIds()).contains(ContextPack.ALERT_ID);
    }

    private static ContextPack pack(List<LogEvidence> logs, List<ChangeEvidence> changes) {
        return new ContextPack("orders-service", "HighErrorRate", "page", "5xx", ALERT, ALERT.minusSeconds(600),
                ALERT.plusSeconds(300), List.of("payments-service"), logs, List.of(), changes, List.of());
    }
}
