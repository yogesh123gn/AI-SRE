package com.aisre.copilot.context;

import com.aisre.copilot.config.CopilotProperties;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RedactorTest {

    private static Redactor redactor(List<String> builtIn, List<String> extra) {
        return new Redactor(new CopilotProperties(null, null, null, null, null,
                new CopilotProperties.Privacy(builtIn, extra, 30), null, null, Map.of()));
    }

    private final Redactor all = redactor(List.of("email", "ip", "jwt", "card"), List.of("ACC-\\d{8}"));

    @Test
    void masksPersonalDataAndSecrets() {
        String line = "user jane.doe@example.com from 10.1.2.3 paid with 4111 1111 1111 1111 for ACC-12345678, "
                + "token=abc123 Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U";

        String out = all.redact(line);

        assertThat(out).contains("[EMAIL]", "[IP]", "[CARD]", "[REDACTED]", "token=[SECRET]")
                .doesNotContain("jane.doe", "10.1.2.3", "4111", "ACC-12345678", "abc123", "eyJhbGci");
    }

    @Test
    void keepsTimestampsIdsAndErrorText() {
        String line = "2026-11-26T16:53:02.123Z order 8c566405-163e-4504-909d-91b3af03c51b failed after 1795710770286 ns: "
                + "java.net.ConnectException: Connection refused";

        assertThat(all.redact(line)).isEqualTo(line);
    }

    @Test
    void onlyEnabledRulesApplyButSecretsAlwaysDo() {
        Redactor emailOnly = redactor(List.of("email"), List.of());

        assertThat(emailOnly.redact("a@b.io 10.0.0.1 password=hunter2")).isEqualTo("[EMAIL] 10.0.0.1 password=[SECRET]");
    }

    @Test
    void luhn() {
        assertThat(Redactor.luhn("4111111111111111")).isTrue();
        assertThat(Redactor.luhn("4111111111111112")).isFalse();
    }
}
