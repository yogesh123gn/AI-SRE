# Slow database queries

## Symptoms
- p95 latency rises on endpoints that hit the database; errors only if timeouts are reached.
- Database CPU or I/O high; `pg_stat_activity` shows long-running queries.
- Connection pool usage climbs because connections are held longer.

## Likely causes
- Missing index or a query plan change after data growth or statistics drift.
- Lock contention from a long transaction or a migration.
- Network latency between the application and the database.

## Confirm
- Check `pg_stat_statements` for the top queries by mean time; run `EXPLAIN ANALYZE`.
- Look for blocked queries (`pg_locks`, `wait_event_type = Lock`).
- Measure round-trip latency to the database host.

## Mitigate now
- Kill the blocking or runaway query; pause the migration or batch job.
- Add the missing index concurrently if it is safe.
- Reduce load on the hot endpoint (cache, rate limit).

## Permanent fix
- Query reviews and index coverage tests; statement timeouts.
- Run migrations in small batches outside peak hours.
