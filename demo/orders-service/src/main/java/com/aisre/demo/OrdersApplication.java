package com.aisre.demo;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

@SpringBootApplication
public class OrdersApplication {
    public static void main(String[] args) {
        SpringApplication.run(OrdersApplication.class, args);
    }

    @Bean
    SimpleClientHttpRequestFactory downstreamRequestFactory(
            @Value("${demo.downstream-connect-timeout-ms}") int connectTimeoutMs,
            @Value("${demo.downstream-read-timeout-ms}") int readTimeoutMs) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeoutMs);
        factory.setReadTimeout(readTimeoutMs);
        return factory;
    }

    @Bean
    RestClient paymentsClient(RestClient.Builder builder, SimpleClientHttpRequestFactory rf,
                              @Value("${demo.payments-url}") String url) {
        return builder.clone().baseUrl(url).requestFactory(rf).build();
    }

    @Bean
    RestClient inventoryClient(RestClient.Builder builder, SimpleClientHttpRequestFactory rf,
                               @Value("${demo.inventory-url}") String url) {
        return builder.clone().baseUrl(url).requestFactory(rf).build();
    }
}

record OrderRequest(String sku, int qty, BigDecimal amount, String country) {}

@RestController
class OrderController {
    private static final Logger log = LoggerFactory.getLogger(OrderController.class);

    private final JdbcTemplate jdbc;
    private final RestClient payments;
    private final RestClient inventory;
    private final String version;

    OrderController(JdbcTemplate jdbc, RestClient paymentsClient, RestClient inventoryClient,
                    @Value("${demo.version}") String version) {
        this.jdbc = jdbc;
        this.payments = paymentsClient;
        this.inventory = inventoryClient;
        this.version = version;
    }

    @EventListener(ApplicationReadyEvent.class)
    void ready() {
        log.info("orders-service started version={}", version);
    }

    @PostMapping("/orders")
    Map<String, Object> create(@RequestBody OrderRequest req) {
        UUID id = UUID.randomUUID();
        inventory.post().uri("/inventory/{sku}/reserve", req.sku())
                .body(Map.of("qty", req.qty()))
                .retrieve().toBodilessEntity();
        Map<?, ?> payment = payments.post().uri("/payments")
                .body(Map.of("orderId", id, "amount", req.amount(), "country", req.country()))
                .retrieve().body(Map.class);
        jdbc.update("INSERT INTO orders(id, sku, qty, amount, status) VALUES (?,?,?,?,?)",
                id, req.sku(), req.qty(), req.amount(), "PAID");
        log.info("order {} created sku={} qty={} payment={}", id, req.sku(), req.qty(),
                payment == null ? null : payment.get("paymentId"));
        return Map.of("orderId", id, "status", "PAID");
    }
}
