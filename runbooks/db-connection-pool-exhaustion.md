# Database connection pool exhaustion

## Symptoms
- Threads waiting for a JDBC connection: `hikaricp_connections_pending` above zero for minutes, `hikaricp_connections_active` pinned at the pool maximum.
- Logs: `SQLTransientConnectionException: <pool> - Connection is not available, request timed out after 2000ms`.
- p95 latency rises first, then 5xx errors on the service and on every caller (orders sees payments fail).

## Likely causes
- Pool size reduced by a recent deploy or config change (`maximum-pool-size`, `HIKARI_MAX`).
- Queries got slower (network latency to the database, lock waits, missing index), so each request holds its connection longer.
- Traffic spike or retry storm with more concurrent requests than connections.
- Connection leak: code paths that do not return connections.

## Confirm
- Compare `hikaricp_connections_max` before and after the last deploy.
- Check `hikaricp_connections_usage_seconds` and database query latency; slow queries with a small pool point to both.
- Look for the `Connection is not available` log line and the time it first appeared relative to the deploy.

## Mitigate now
- Roll back the deploy or config change that shrank the pool.
- Temporarily raise the pool size (stay below the database's `max_connections`).
- Shed load or lower client retries if a retry storm is amplifying the problem.

## Permanent fix
- Size the pool from measured concurrency × query time, and load-test config changes.
- Alert on pending connections, not only on errors.
- Fix slow queries; add statement timeouts; enable leak detection (`leakDetectionThreshold`).
