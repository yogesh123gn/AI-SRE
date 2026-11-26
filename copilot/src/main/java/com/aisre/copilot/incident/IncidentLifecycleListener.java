package com.aisre.copilot.incident;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Runs only after the incident transaction commits. M4 triggers the analysis from IncidentOpened;
 * M5 stores resolved incidents as PAST_INCIDENT memory.
 */
@Component
public class IncidentLifecycleListener {

    private static final Logger log = LoggerFactory.getLogger(IncidentLifecycleListener.class);

    @TransactionalEventListener
    public void opened(IncidentService.IncidentOpened e) {
        log.info("incident {} opened: {} on {}", e.incidentId(), e.alertname(), e.service());
    }

    @TransactionalEventListener
    public void resolved(IncidentService.IncidentResolved e) {
        log.info("incident {} resolved: {} on {}", e.incidentId(), e.alertname(), e.service());
    }
}
