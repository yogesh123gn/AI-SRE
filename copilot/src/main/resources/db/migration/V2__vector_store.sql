-- Knowledge store used by Spring AI's PgVectorStore (initialize-schema: false, so the schema is owned here).
-- metadata is JSONB so feedback scoring can update it in place (jsonb_set) in M5.
CREATE TABLE vector_store (
  id        UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  content   TEXT,
  metadata  JSONB,
  embedding vector(768)
);
CREATE INDEX ix_vector_store_embedding ON vector_store USING hnsw (embedding vector_cosine_ops);
CREATE INDEX ix_vector_store_source ON vector_store ((metadata->>'source'));
