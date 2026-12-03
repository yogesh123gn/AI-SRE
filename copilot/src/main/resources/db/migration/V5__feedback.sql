-- M5 feedback: one vote per hypothesis of an incident; changing a vote updates the row (and reverses its score).
ALTER TABLE feedback ALTER COLUMN hypothesis_index SET NOT NULL;
ALTER TABLE feedback ADD COLUMN updated_at TIMESTAMPTZ NOT NULL DEFAULT now();
CREATE UNIQUE INDEX uq_feedback_hypothesis ON feedback(incident_id, hypothesis_index);
-- the cache looks up analyses copied from an incident
CREATE INDEX ix_analysis_cached_from ON analysis(cached_from) WHERE cached_from IS NOT NULL;
