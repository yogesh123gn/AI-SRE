package com.aisre.copilot.knowledge;

import com.aisre.copilot.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * M3 "done when": recall@3 >= 80% on 15 query -> expected-runbook pairs. Uses the real embedding API, so it only
 * runs when an OpenAI key is available (env var or the repo's .env); costs a fraction of a cent.
 */
@IntegrationTest
@EnabledIf("openAiKeyAvailable")
class RunbookRecallTest {

    /** Queries are written like alert summaries and log lines, not like runbook titles. */
    private static final List<Map.Entry<String, String>> CASES = List.of(
            Map.entry("payments-pool - Connection is not available, request timed out after 2000ms; hikaricp pending 9",
                    "db-connection-pool-exhaustion"),
            Map.entry("DbPoolSaturated on payments-service right after deploy v2-pool HIKARI_MAX=2",
                    "db-connection-pool-exhaustion"),
            Map.entry("Could not open JDBC Connection for transaction: java.net.ConnectException: Connection refused",
                    "database-unavailable"),
            Map.entry("inventory-service 100% errors CannotGetJdbcConnectionException, health shows db DOWN",
                    "database-unavailable"),
            Map.entry("orders-service p95 above 1s, ResourceAccessException Read timed out calling payments-service",
                    "slow-downstream-dependency"),
            Map.entry("orders-service errors after deploy v2-badconfig: Connection refused to payments-service:9999",
                    "bad-config-deploy"),
            Map.entry("java.lang.NullPointerException at PaymentController.normalizeCurrency after deploying v2",
                    "code-regression-after-deploy"),
            Map.entry("ERROR: deadlock detected while updating orders and payments rows",
                    "database-deadlocks"),
            Map.entry("OutOfMemoryError: Java heap space, container exit code 137 restarted",
                    "jvm-out-of-memory"),
            Map.entry("consumer group lag increasing on partition 2, rebalancing every few minutes",
                    "kafka-consumer-lag"),
            Map.entry("SSLHandshakeException PKIX path validation failed: certificate has expired",
                    "tls-certificate-expired"),
            Map.entry("No space left on device when writing to /var/lib/postgresql",
                    "disk-full"),
            Map.entry("gateway returns 429 Too Many Requests with Retry-After header",
                    "third-party-rate-limiting"),
            Map.entry("errors started right after the new-checkout flag was enabled for 20% of users",
                    "bad-feature-flag"),
            Map.entry("pod in CrashLoopBackOff, restarts increasing after rollout",
                    "container-crash-loop"));

    @Autowired RunbookLoader loader;
    @Autowired KnowledgeService knowledge;

    static boolean openAiKeyAvailable() throws IOException {
        String env = System.getenv("OPENAI_API_KEY");
        if (env != null && !env.isBlank()) {
            return true;
        }
        Path dotEnv = Path.of("../.env");
        return Files.exists(dotEnv) && Files.readAllLines(dotEnv).stream()
                .anyMatch(l -> l.startsWith("OPENAI_API_KEY=") && l.length() > "OPENAI_API_KEY=".length());
    }

    @Test
    void recallAt3IsAtLeast80PercentAndUnchangedFilesAreSkipped() {
        RunbookLoader.SyncReport first = loader.sync();
        assertThat(first.loaded() + first.unchanged()).isGreaterThanOrEqualTo(15);

        int hits = 0;
        List<String> misses = new ArrayList<>();
        for (var c : CASES) {
            List<String> top3 = knowledge.searchSources(c.getKey(), 3).stream().map(KnowledgeService.Hit::source).toList();
            if (top3.contains(c.getValue())) {
                hits++;
            } else {
                misses.add(c.getValue() + " <- \"" + c.getKey() + "\" got " + top3);
            }
        }
        double recall = (double) hits / CASES.size();
        System.out.printf("recall@3 = %d/%d = %.0f%%%n", hits, CASES.size(), recall * 100);
        misses.forEach(m -> System.out.println("  miss: " + m));
        assertThat(recall).isGreaterThanOrEqualTo(0.8);

        RunbookLoader.SyncReport second = loader.sync();
        assertThat(second.loaded()).isZero();
        assertThat(second.unchanged()).isEqualTo(first.loaded() + first.unchanged());
    }
}
