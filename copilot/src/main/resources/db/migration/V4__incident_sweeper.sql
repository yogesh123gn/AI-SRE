-- M5 sweeper: find incidents stuck in a state (app died mid-flow) and bound how often one is re-analyzed.
-- started_at is when the alert began firing, so it cannot tell how long an incident has been in its status.
ALTER TABLE incident ADD COLUMN status_changed_at TIMESTAMPTZ NOT NULL DEFAULT now();
ALTER TABLE incident ADD COLUMN analysis_attempts INT NOT NULL DEFAULT 0;
CREATE INDEX ix_incident_status_changed ON incident(status, status_changed_at);
