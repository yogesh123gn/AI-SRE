package com.aisre.copilot.intake;

import com.aisre.copilot.config.CopilotProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Shared-secret check for inbound webhooks: {@code Authorization: Bearer <secret>}. */
@Component
public class WebhookAuth {

    private static final String BEARER = "Bearer ";

    private final byte[] secret;

    public WebhookAuth(CopilotProperties props) {
        String configured = props.alertSource().secret();
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException("copilot.alert-source.secret (WEBHOOK_SECRET) must be set");
        }
        this.secret = configured.getBytes(StandardCharsets.UTF_8);
    }

    public void check(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.startsWith(BEARER)
                || !MessageDigest.isEqual(secret, authorizationHeader.substring(BEARER.length()).trim()
                        .getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "invalid webhook secret");
        }
    }
}
