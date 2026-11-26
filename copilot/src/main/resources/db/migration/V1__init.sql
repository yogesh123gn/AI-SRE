CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE incident (
  id                UUID PRIMARY KEY,
  service           TEXT NOT NULL,
  alertname         TEXT NOT NULL,
  alert_fingerprint TEXT NOT NULL,
  signature         TEXT,
  severity          TEXT,
  status            TEXT NOT NULL,          -- OPEN, ANALYZING, ANALYZED, RESOLVED
  started_at        TIMESTAMPTZ NOT NULL,
  resolved_at       TIMESTAMPTZ,
  context           JSONB
);
-- at most one unresolved incident per alert fingerprint; this index decides races between consumers
CREATE UNIQUE INDEX uq_open_incident ON incident(alert_fingerprint) WHERE status <> 'RESOLVED';
CREATE INDEX ix_incident_started ON incident(started_at DESC);

CREATE TABLE alert_event (                  -- every webhook delivery, deduplicated
  id          TEXT PRIMARY KEY,             -- fingerprint | startsAt | status
  incident_id UUID REFERENCES incident(id),
  payload     JSONB,
  received_at TIMESTAMPTZ DEFAULT now()
);
CREATE INDEX ix_alert_event_incident ON alert_event(incident_id);

CREATE TABLE analysis (
  id             UUID PRIMARY KEY,
  incident_id    UUID UNIQUE REFERENCES incident(id),
  source         TEXT NOT NULL,             -- LLM | CACHE | FALLBACK
  investigation  JSONB,
  verification   JSONB,
  top_root_cause TEXT,
  top_confidence REAL,
  model          TEXT,
  latency_ms     INT,
  created_at     TIMESTAMPTZ DEFAULT now()
);

CREATE TABLE feedback (
  id                UUID PRIMARY KEY,
  incident_id       UUID REFERENCES incident(id),
  hypothesis_index  INT,
  correct           BOOLEAN NOT NULL,
  actual_root_cause TEXT,
  created_at        TIMESTAMPTZ DEFAULT now()
);

CREATE TABLE change_event (
  id          TEXT PRIMARY KEY,
  service     TEXT,
  type        TEXT,
  description TEXT,
  ts          TIMESTAMPTZ
);
CREATE INDEX ix_change_event_service_ts ON change_event(service, ts DESC);
-- vector_store: created by Spring AI in M3 (768 dims, HNSW)
