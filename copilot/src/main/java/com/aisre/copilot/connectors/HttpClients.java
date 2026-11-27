package com.aisre.copilot.connectors;

import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/** Read-only connector clients get short timeouts: a slow log store must not stall the analysis. */
public final class HttpClients {

    public static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    public static final Duration READ_TIMEOUT = Duration.ofSeconds(8);

    private HttpClients() {}

    public static RestClient create(RestClient.Builder builder, String baseUrl) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(CONNECT_TIMEOUT);
        factory.setReadTimeout(READ_TIMEOUT);
        return builder.clone().baseUrl(baseUrl).requestFactory(factory).build();
    }

    /** Fills {@code {{service}}} in a configured query template. */
    public static String fill(String template, String service) {
        return template.replace("{{service}}", service);
    }
}
