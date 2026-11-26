package com.aisre.demo;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

@SpringBootApplication
public class PaymentsApplication {
    public static void main(String[] args) {
        SpringApplication.run(PaymentsApplication.class, args);
    }
}

record PaymentRequest(UUID orderId, BigDecimal amount, String country) {}

@RestController
class PaymentController {
    private static final Logger log = LoggerFactory.getLogger(PaymentController.class);
    private static final Map<String, String> CURRENCY_BY_COUNTRY = Map.of("US", "USD", "IN", "INR", "DE", "EUR");

    private final JdbcTemplate jdbc;
    private final String version;
    private final String faultMode;

    PaymentController(JdbcTemplate jdbc,
                      @Value("${demo.version}") String version,
                      @Value("${demo.fault-mode}") String faultMode) {
        this.jdbc = jdbc;
        this.version = version;
        this.faultMode = faultMode;
    }

    @EventListener(ApplicationReadyEvent.class)
    void ready() {
        log.info("payments-service started version={} faultMode={}", version, faultMode);
    }

    @PostMapping("/payments")
    @Transactional
    Map<String, Object> pay(@RequestBody PaymentRequest req) {
        String currency = normalizeCurrency(req.country());
        UUID id = UUID.randomUUID();
        // simulate fraud-check work while holding the connection, so pool size matters
        jdbc.queryForObject("SELECT pg_sleep(0.02) IS NULL", Boolean.class);
        jdbc.update("INSERT INTO payment(id, order_id, amount, currency) VALUES (?,?,?,?)",
                id, req.orderId(), req.amount(), currency);
        log.info("payment {} captured for order {} amount={} {}", id, req.orderId(), req.amount(), currency);
        return Map.of("paymentId", id, "status", "CAPTURED", "currency", currency);
    }

    String normalizeCurrency(String country) {
        if ("npe".equals(faultMode)) {
            // v2 bug: lookup by lower-cased code always misses and the result is used unchecked
            String currency = CURRENCY_BY_COUNTRY.get(country == null ? null : country.toLowerCase());
            return currency.toUpperCase();
        }
        return CURRENCY_BY_COUNTRY.getOrDefault(country == null ? "US" : country.toUpperCase(), "USD");
    }
}
