package com.aisre.copilot.context;

import com.aisre.copilot.connectors.LogSource.LogLine;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class FingerprinterTest {

    /** Shape of a real entry from the demo (loki4j pattern "%-5level [%thread] %logger - %msg%n%ex"). */
    static String npe(int exec, String orderId) {
        return "ERROR [http-nio-8080-exec-" + exec + "] o.a.c.c.C.[.[.[/].[dispatcherServlet] - Servlet.service() for "
                + "servlet [dispatcherServlet] in context with path [] threw exception [Request processing failed: "
                + "java.lang.NullPointerException: Cannot invoke \"String.toUpperCase()\" because \"currency\" is null] "
                + "with root cause\n"
                + "java.lang.NullPointerException: Cannot invoke \"String.toUpperCase()\" because \"currency\" is null\n"
                + "\tat com.aisre.demo.PaymentController.normalizeCurrency(PaymentsApplication.java:70)\n"
                + "\tat com.aisre.demo.PaymentController.pay(PaymentsApplication.java:54)\n"
                + "\tat java.base/jdk.internal.reflect.DirectMethodHandleAccessor.invoke(Unknown Source)\n"
                + " order " + orderId;
    }

    static String connectionRefused(int exec) {
        return "ERROR [http-nio-8080-exec-" + exec + "] o.a.c.c.C.[.[.[/].[dispatcherServlet] - Servlet.service() threw "
                + "exception [Request processing failed: org.springframework.transaction.CannotCreateTransactionException: "
                + "Could not open JDBC Connection for transaction] with root cause\n"
                + "java.net.ConnectException: Connection refused\n"
                + "\tat java.base/sun.nio.ch.Net.pollConnect(Native Method)\n"
                + "\tat org.postgresql.core.PGStream.createSocket(PGStream.java:243)\n";
    }

    @Test
    void groupsByRootCauseAndApplicationFrame() {
        List<LogLine> lines = new ArrayList<>();
        Instant t = Instant.parse("2026-11-26T16:53:00Z");
        for (int i = 0; i < 40; i++) {
            lines.add(new LogLine(t.plusSeconds(i), npe(i % 10, "8c566405-163e-4504-909d-91b3af03c51" + (i % 10))));
        }
        for (int i = 0; i < 5; i++) {
            lines.add(new LogLine(t.plusSeconds(100 + i), connectionRefused(i)));
        }

        List<Fingerprinter.Signature> sigs = Fingerprinter.fingerprint(lines, 5);

        assertThat(sigs).hasSize(2);
        assertThat(sigs.get(0).count()).isEqualTo(40);
        assertThat(sigs.get(0).signature())
                .startsWith("java.lang.NullPointerException")
                .endsWith("@ com.aisre.demo.PaymentController.normalizeCurrency");
        assertThat(sigs.get(0).firstSeen()).isEqualTo(t);
        assertThat(sigs.get(0).sample()).contains("root cause: java.lang.NullPointerException");
        assertThat(sigs.get(1).signature()).isEqualTo("java.net.ConnectException: Connection refused @ sun.nio.ch.Net.pollConnect");
    }

    /** The three entries Spring Boot logs when a service fails to start, as seen in the demo. */
    @Test
    void startupFailurePrefersTheEntryWithTheRealRootCause() {
        Instant t = Instant.parse("2026-11-26T17:31:29Z");
        String warn = "WARN  [main] o.s.b.w.s.c.AnnotationConfigServletWebServerApplicationContext - Exception encountered "
                + "during context initialization - cancelling refresh attempt: org.springframework.beans.factory."
                + "BeanCreationException: Error creating bean with name 'dataSourceScriptDatabaseInitializer': Failed to "
                + "execute database script";
        String report = "ERROR [main] o.s.b.a.l.ConditionEvaluationReportLogger - \n\nError starting ApplicationContext. "
                + "To display the condition evaluation report re-run your application with 'debug' enabled.";
        String failed = "ERROR [main] o.s.boot.SpringApplication - Application run failed\n"
                + "org.springframework.beans.factory.BeanCreationException: Error creating bean with name 'x'\n"
                + "\tat org.springframework.beans.factory.support.AbstractBeanFactory.getBean(AbstractBeanFactory.java:1)\n"
                + "Caused by: java.sql.SQLTransientConnectionException: payments-pool - Connection is not available, "
                + "request timed out after 2018ms (total=0, active=0, idle=0, waiting=0)\n"
                + "\tat com.zaxxer.hikari.pool.HikariPool.createTimeoutException(HikariPool.java:714)\n";
        List<LogLine> lines = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            lines.add(new LogLine(t.plusSeconds(i * 30), warn));
            lines.add(new LogLine(t.plusSeconds(i * 30 + 1), report));
            lines.add(new LogLine(t.plusSeconds(i * 30 + 2), failed));
        }

        List<Fingerprinter.Signature> sigs = Fingerprinter.fingerprint(lines, 3);

        assertThat(sigs.getFirst().signature()).startsWith(
                "java.sql.SQLTransientConnectionException: payments-pool - Connection is not available");
        assertThat(sigs).extracting(Fingerprinter.Signature::sample)
                .anySatisfy(s -> assertThat(s).contains("Error starting ApplicationContext"));
        assertThat(sigs).extracting(Fingerprinter.Signature::signature)
                .anySatisfy(s -> assertThat(s).startsWith("org.springframework.beans.factory.BeanCreationException"));
    }

    @Test
    void lineWithoutStackTraceIsNormalized() {
        var lines = List.of(
                new LogLine(Instant.now(), "ERROR [main] c.e.Job - batch 1234 failed for 8c566405-163e-4504-909d-91b3af03c51b"),
                new LogLine(Instant.now(), "ERROR [main] c.e.Job - batch 98 failed for 11111111-163e-4504-909d-91b3af03c51b"));

        var sigs = Fingerprinter.fingerprint(lines, 5);

        assertThat(sigs).singleElement().satisfies(s -> {
            assertThat(s.count()).isEqualTo(2);
            assertThat(s.signature()).isEqualTo("c.e.Job - batch <n> failed for <uuid>");
        });
    }

    @Test
    void keepsOnlyTopN() {
        List<LogLine> lines = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            lines.add(new LogLine(Instant.now(), "ERROR [main] c.e.Job - failure kind " + (char) ('a' + i)));
        }
        assertThat(Fingerprinter.fingerprint(lines, 3)).hasSize(3);
    }
}
