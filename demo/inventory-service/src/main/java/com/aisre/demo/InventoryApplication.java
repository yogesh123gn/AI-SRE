package com.aisre.demo;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

@SpringBootApplication
public class InventoryApplication {
    public static void main(String[] args) {
        SpringApplication.run(InventoryApplication.class, args);
    }
}

record ReserveRequest(int qty) {}

@RestController
class InventoryController {
    private static final Logger log = LoggerFactory.getLogger(InventoryController.class);

    private final JdbcTemplate jdbc;
    private final String version;

    InventoryController(JdbcTemplate jdbc, @Value("${demo.version}") String version) {
        this.jdbc = jdbc;
        this.version = version;
    }

    @EventListener(ApplicationReadyEvent.class)
    void ready() {
        log.info("inventory-service started version={}", version);
    }

    @PostMapping("/inventory/{sku}/reserve")
    Map<String, Object> reserve(@PathVariable String sku, @RequestBody ReserveRequest req) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO reservation(id, sku, qty) VALUES (?,?,?)", id, sku, req.qty());
        log.info("reserved {} x {} reservation={}", req.qty(), sku, id);
        return Map.of("reservationId", id, "sku", sku, "qty", req.qty());
    }
}
