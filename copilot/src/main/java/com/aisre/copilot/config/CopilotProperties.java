package com.aisre.copilot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/** Binds {@code copilot.*} from copilot.yml. Everything company-specific is configuration, not code. */
@ConfigurationProperties("copilot")
public record CopilotProperties(
        AlertSource alertSource,
        ChangeSource changeSource,
        LogSource logSource,
        MetricSource metricSource,
        Llm llm,
        Privacy privacy,
        Knowledge knowledge,
        @DefaultValue Analysis analysis,
        @DefaultValue Map<String, ServiceInfo> services) {

    public record AlertSource(@DefaultValue("alertmanager") String type,
                              @DefaultValue("service") String serviceLabel,
                              String secret) {}

    public record ChangeSource(@DefaultValue("webhook") String type) {}

    public record LogSource(String type, String url, String query) {}

    public record MetricSource(String type, String url, @DefaultValue Map<String, String> queries) {}

    public record Llm(@DefaultValue("openai") String provider, String baseUrl, String apiKey,
                      String chatModel, String embeddingModel,
                      @DefaultValue("768") int embeddingDimensions,
                      @DefaultValue("false") boolean allowExternal,
                      @DefaultValue Resilience resilience) {}

    /**
     * Guards around each LLM call: a hard per-attempt timeout, retries, a circuit breaker that skips straight
     * to the retrieval-only fallback while the LLM keeps failing, and a rate limit on calls (cost control).
     * {@code rateLimitCalls} 0 = unlimited.
     */
    public record Resilience(@DefaultValue("30s") Duration timeout,
                             @DefaultValue("3") int maxAttempts,
                             @DefaultValue("1s") Duration retryWait,
                             @DefaultValue("50") float failureRateThreshold,
                             @DefaultValue("10") int slidingWindow,
                             @DefaultValue("4") int minimumCalls,
                             @DefaultValue("60s") Duration openFor,
                             @DefaultValue("10") int rateLimitCalls,
                             @DefaultValue("1m") Duration rateLimitPeriod,
                             @DefaultValue("20s") Duration rateLimitWait) {}

    /** {@code cacheTtl} 0 = no signature cache. */
    public record Analysis(@DefaultValue("true") boolean autoAnalyze,
                           @DefaultValue("6h") Duration cacheTtl,
                           @DefaultValue Sweeper sweeper) {}

    /**
     * Re-triggers incidents stuck in a state (the app died mid-flow) and re-runs recent FALLBACK analyses once the
     * LLM may be back. {@code maxAttempts} bounds analyses per incident, the first one included.
     */
    public record Sweeper(@DefaultValue("true") boolean enabled,
                          @DefaultValue("30s") Duration interval,
                          @DefaultValue("2m") Duration openAfter,
                          @DefaultValue("10m") Duration analyzingAfter,
                          @DefaultValue("5m") Duration fallbackRetryAfter,
                          @DefaultValue("3") int maxAttempts) {}

    public record Privacy(@DefaultValue List<String> redact, @DefaultValue List<String> extraPatterns,
                          @DefaultValue("30") int retentionDays) {}

    /** {@code quarantineScore}: a source whose feedback score falls to this value is no longer retrieved. */
    public record Knowledge(@DefaultValue("runbooks") String path, @DefaultValue("true") boolean loadOnStartup,
                            @DefaultValue("-2") double quarantineScore) {}

    public record ServiceInfo(@DefaultValue List<String> dependsOn, String owner) {}

    /** Services the given one depends on, from the optional catalog (empty for unknown services). */
    public List<String> dependenciesOf(String service) {
        ServiceInfo info = services.get(service);
        return info == null ? List.of() : info.dependsOn();
    }
}
