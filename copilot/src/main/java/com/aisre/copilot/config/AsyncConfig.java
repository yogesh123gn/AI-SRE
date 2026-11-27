package com.aisre.copilot.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;

/** Analyses run on Spring Boot's application task executor (spring.task.execution.*), off the Kafka consumer thread. */
@Configuration
@EnableAsync
public class AsyncConfig {
}
