-- M5 signature cache: a CACHE analysis is a copy of an earlier LLM analysis of an incident with the same signature.
ALTER TABLE analysis ADD COLUMN cached_from UUID REFERENCES incident(id);
CREATE INDEX ix_incident_signature ON incident(signature);
