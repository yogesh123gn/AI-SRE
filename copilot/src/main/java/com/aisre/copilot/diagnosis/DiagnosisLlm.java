package com.aisre.copilot.diagnosis;

import com.aisre.copilot.config.CopilotProperties;
import com.aisre.copilot.diagnosis.Diagnosis.Investigation;
import com.aisre.copilot.diagnosis.Diagnosis.Verification;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.RequestNotPermitted;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ResponseEntity;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * The two LLM calls. The verifier never sees the investigator's prompt, sources or reasoning, only its claims.
 *
 * <p>Every call goes through retry -> rate limiter -> circuit breaker -> hard timeout. The rate limiter sits
 * outside the breaker so that being throttled never counts as an LLM failure, and throttled calls are not retried.
 * Failures surface as exceptions, which {@link CopilotService} turns into the retrieval-only fallback
 * (investigator) or unverified hypotheses (verifier).
 */
@Component
public class DiagnosisLlm implements DisposableBean {

    public record Result<T>(T value, String model) {}

    /** The LLM did not answer within copilot.llm.resilience.timeout. */
    public static class LlmTimeoutException extends RuntimeException {
        LlmTimeoutException(Duration timeout) {
            super("LLM call timed out after " + timeout.toMillis() + " ms");
        }
    }

    private static final Logger log = LoggerFactory.getLogger(DiagnosisLlm.class);

    private final ChatClient chat;
    private final Resource investigatorSystem;
    private final Resource investigatorUser;
    private final Resource verifierSystem;
    private final Resource verifierUser;
    private final Duration timeout;
    private final CircuitBreaker breaker;
    private final Retry retry;
    private final CopilotProperties.Resilience settings;
    /** Null when unlimited. Replaced only by tests ({@link #limitRate}, {@link #resetGuards}). */
    private volatile RateLimiter rateLimiter;
    // Virtual threads: a call abandoned on timeout costs almost nothing while its HTTP read runs out.
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public DiagnosisLlm(ChatClient.Builder builder, CopilotProperties props,
                        @Value("classpath:prompts/investigator-system.st") Resource investigatorSystem,
                        @Value("classpath:prompts/investigator-user.st") Resource investigatorUser,
                        @Value("classpath:prompts/verifier-system.st") Resource verifierSystem,
                        @Value("classpath:prompts/verifier-user.st") Resource verifierUser) {
        this.chat = builder.build();
        this.investigatorSystem = investigatorSystem;
        this.investigatorUser = investigatorUser;
        this.verifierSystem = verifierSystem;
        this.verifierUser = verifierUser;

        CopilotProperties.Resilience r = props.llm().resilience();
        this.settings = r;
        this.timeout = r.timeout();
        this.rateLimiter = configuredRateLimiter();
        this.breaker = CircuitBreaker.of("llm", CircuitBreakerConfig.custom()
                .failureRateThreshold(r.failureRateThreshold())
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(r.slidingWindow())
                .minimumNumberOfCalls(r.minimumCalls())
                .waitDurationInOpenState(r.openFor())
                .permittedNumberOfCallsInHalfOpenState(2)
                .build());
        this.retry = Retry.of("llm", RetryConfig.custom()
                .maxAttempts(Math.max(1, r.maxAttempts()))
                .intervalFunction(IntervalFunction.ofExponentialBackoff(r.retryWait(), 2.0))
                // an open circuit or a permanent error (bad key, unknown model) will not get better by retrying
                .ignoreExceptions(CallNotPermittedException.class, RequestNotPermitted.class, NonTransientAiException.class)
                .build());
        breaker.getEventPublisher().onStateTransition(e ->
                log.warn("LLM circuit breaker {}", e.getStateTransition()));
        retry.getEventPublisher().onRetry(e ->
                log.info("LLM call failed (attempt {}), retrying: {}", e.getNumberOfRetryAttempts(), e.getLastThrowable().toString()));
    }

    public Result<Investigation> investigate(String evidence, String sources) {
        return guarded(() -> {
            ResponseEntity<ChatResponse, Investigation> r = chat.prompt()
                    .system(investigatorSystem)
                    .user(u -> u.text(investigatorUser).param("evidence", evidence).param("sources", sources))
                    .call()
                    .responseEntity(Investigation.class);
            return new Result<>(require(r.entity(), "investigation"), model(r.response()));
        });
    }

    public Result<Verification> verify(String evidence, String hypotheses) {
        return guarded(() -> {
            ResponseEntity<ChatResponse, Verification> r = chat.prompt()
                    .system(verifierSystem)
                    .user(u -> u.text(verifierUser).param("evidence", evidence).param("hypotheses", hypotheses))
                    .call()
                    .responseEntity(Verification.class);
            return new Result<>(require(r.entity(), "verification"), model(r.response()));
        });
    }

    /** Circuit breaker state (CLOSED, OPEN, HALF_OPEN...), for diagnostics. */
    public CircuitBreaker.State circuitState() {
        return breaker.getState();
    }

    /** Tests only: forget earlier failures and restore the configured rate limit. */
    void resetGuards() {
        breaker.reset();
        rateLimiter = configuredRateLimiter();
    }

    /** Tests only: a fresh rate limiter with a full allowance of {@code calls}. */
    void limitRate(int calls, Duration period, Duration wait) {
        rateLimiter = rateLimiter(calls, period, wait);
    }

    private RateLimiter configuredRateLimiter() {
        return settings.rateLimitCalls() > 0
                ? rateLimiter(settings.rateLimitCalls(), settings.rateLimitPeriod(), settings.rateLimitWait())
                : null;
    }

    private static RateLimiter rateLimiter(int calls, Duration period, Duration wait) {
        RateLimiter limiter = RateLimiter.of("llm", RateLimiterConfig.custom()
                .limitForPeriod(calls)
                .limitRefreshPeriod(period)
                .timeoutDuration(wait)
                .build());
        limiter.getEventPublisher().onFailure(e ->
                log.warn("LLM rate limit reached ({} calls per {}); call not made", calls, period));
        return limiter;
    }

    // Retry is outermost, so every attempt takes a rate-limit permit and is recorded by the breaker, and an
    // opening circuit or an exhausted rate limit stops further attempts.
    private <T> T guarded(Supplier<T> call) {
        Supplier<T> inner = CircuitBreaker.decorateSupplier(breaker, () -> withTimeout(call));
        RateLimiter limiter = rateLimiter;
        if (limiter != null) {
            inner = RateLimiter.decorateSupplier(limiter, inner);
        }
        return Retry.decorateSupplier(retry, inner).get();
    }

    private <T> T withTimeout(Supplier<T> call) {
        Future<T> future = executor.submit(call::get);
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new LlmTimeoutException(timeout);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for the LLM", e);
        }
    }

    private static <T> T require(T value, String what) {
        if (value == null) {
            throw new IllegalStateException("LLM returned no " + what);
        }
        return value;
    }

    private static String model(ChatResponse response) {
        return response == null || response.getMetadata() == null ? null : response.getMetadata().getModel();
    }

    @Override
    public void destroy() {
        executor.shutdownNow();
    }
}
