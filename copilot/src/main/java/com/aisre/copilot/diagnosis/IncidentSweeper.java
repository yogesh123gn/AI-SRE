package com.aisre.copilot.diagnosis;

import com.aisre.copilot.config.CopilotProperties;
import com.aisre.copilot.incident.IncidentRepository;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Failure-table row "app dies between incident and analysis", plus recovery from LLM outages. Every
 * {@code interval} it:
 * <ol>
 *   <li>analyzes incidents OPEN for longer than {@code openAfter} (the IncidentOpened event was lost);</li>
 *   <li>finishes or redoes incidents ANALYZING for longer than {@code analyzingAfter} (the run died);</li>
 *   <li>re-runs FALLBACK analyses older than {@code fallbackRetryAfter}, at most {@code maxAttempts} analyses per
 *       incident in total, and only while the LLM circuit is not open.</li>
 * </ol>
 * Analyses are claimed with conditional status updates, so a sweep racing a normal analysis does no harm.
 * Single instance: with several copilot instances each would sweep, which is safe but wasteful.
 */
@Component
public class IncidentSweeper implements DisposableBean {

    record Thresholds(Duration openAfter, Duration analyzingAfter, Duration fallbackRetryAfter, int maxAttempts) {}

    record SweepReport(int stuckOpen, int staleAnalyzing, int completed, int fallbacksRetried) {
        boolean isEmpty() {
            return stuckOpen + staleAnalyzing + completed + fallbacksRetried == 0;
        }
    }

    static final int BATCH = 50;

    private static final Logger log = LoggerFactory.getLogger(IncidentSweeper.class);

    private final IncidentRepository incidents;
    private final AnalysisRepository analyses;
    private final CopilotService copilot;
    private final DiagnosisLlm llm;
    private final CopilotProperties.Sweeper config;
    private ScheduledExecutorService scheduler;

    public IncidentSweeper(IncidentRepository incidents, AnalysisRepository analyses, CopilotService copilot,
                           DiagnosisLlm llm, CopilotProperties props) {
        this.incidents = incidents;
        this.analyses = analyses;
        this.copilot = copilot;
        this.llm = llm;
        this.config = props.analysis().sweeper();
    }

    /** Starts after the app is ready, so a restart first finishes startup and then picks up what the crash left. */
    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (!config.enabled()) {
            log.info("incident sweeper disabled");
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "incident-sweeper");
            t.setDaemon(true);
            return t;
        });
        long interval = config.interval().toMillis();
        scheduler.scheduleWithFixedDelay(this::sweep, interval, interval, TimeUnit.MILLISECONDS);
    }

    public void sweep() {
        try {
            SweepReport report = sweep(new Thresholds(config.openAfter(), config.analyzingAfter(),
                    config.fallbackRetryAfter(), config.maxAttempts()));
            if (!report.isEmpty()) {
                log.info("sweeper: {}", report);
            }
        } catch (RuntimeException e) {
            log.warn("sweep failed, will retry next interval: {}", e.toString());
        }
    }

    SweepReport sweep(Thresholds t) {
        int stuckOpen = 0;
        for (UUID id : incidents.inStatusLongerThan("OPEN", t.openAfter(), BATCH)) {
            log.info("incident {} still OPEN after {}; analyzing", id, t.openAfter());
            copilot.analyzeAsync(id, false);
            stuckOpen++;
        }

        int staleAnalyzing = 0;
        int completed = 0;
        for (UUID id : incidents.inStatusLongerThan("ANALYZING", t.analyzingAfter(), BATCH)) {
            if (analyses.find(id).isPresent()) {
                // the run saved its analysis and died before the status update
                incidents.markAnalyzed(id);
                completed++;
            } else if (incidents.reopenStale(id, t.analyzingAfter())) {
                log.info("incident {} stuck ANALYZING for {}; analyzing again", id, t.analyzingAfter());
                copilot.analyzeAsync(id, false);
                staleAnalyzing++;
            }
        }

        int fallbacksRetried = 0;
        if (llm.circuitState() != CircuitBreaker.State.OPEN) {
            for (UUID id : incidents.retryableFallbacks(t.fallbackRetryAfter(), t.maxAttempts(), BATCH)) {
                if (incidents.claimFallbackRetry(id, t.maxAttempts())) {
                    log.info("incident {} has a FALLBACK analysis; trying the LLM again", id);
                    copilot.retryClaimedAsync(id);
                    fallbacksRetried++;
                }
            }
        }
        return new SweepReport(stuckOpen, staleAnalyzing, completed, fallbacksRetried);
    }

    @Override
    public void destroy() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }
}
