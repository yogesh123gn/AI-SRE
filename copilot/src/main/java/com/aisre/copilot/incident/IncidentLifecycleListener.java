package com.aisre.copilot.incident;

import com.aisre.copilot.diagnosis.CopilotService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Runs only after the incident transaction commits, so analysis never starts for an incident that was rolled
 * back. M5 adds PAST_INCIDENT memory on resolve.
 */
@Component
public class IncidentLifecycleListener {

    private static final Logger log = LoggerFactory.getLogger(IncidentLifecycleListener.class);

    private final CopilotService copilot;
    private final boolean autoAnalyze;

    public IncidentLifecycleListener(CopilotService copilot,
                                     @Value("${copilot.analysis.auto-analyze:true}") boolean autoAnalyze) {
        this.copilot = copilot;
        this.autoAnalyze = autoAnalyze;
    }

    @TransactionalEventListener
    public void opened(IncidentService.IncidentOpened e) {
        log.info("incident {} opened: {} on {}", e.incidentId(), e.alertname(), e.service());
        if (autoAnalyze) {
            copilot.analyzeAsync(e.incidentId(), false);
        }
    }

    @TransactionalEventListener
    public void resolved(IncidentService.IncidentResolved e) {
        log.info("incident {} resolved: {} on {}", e.incidentId(), e.alertname(), e.service());
    }
}
