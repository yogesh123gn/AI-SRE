# Database unavailable or unreachable

## Symptoms
- Sudden jump to near 100% 5xx on the service that owns the database, and on its callers.
- Logs: `java.net.ConnectException: Connection refused`, `CannotGetJdbcConnectionException: Failed to obtain JDBC Connection`, `Could not open JDBC Connection for transaction`.
- Health check `/actuator/health` reports `db: DOWN`.

## Likely causes
- Database process down, restarting or failing over.
- Network path to the database broken (security group, firewall, proxy, DNS).
- Credentials rotated or expired; `max_connections` reached on the server.

## Confirm
- Connect to the database from a host in the same network; check the database's own logs and uptime.
- Distinguish `Connection refused` (nothing listening / path blocked) from authentication errors (`password authentication failed`) and `too many clients`.
- Check whether other services using the same database are failing too.

## Mitigate now
- Restore the database or the network path; fail over to a replica if one exists.
- If credentials changed, roll back the secret or redeploy with the new one.
- Return a clear 503 from callers instead of timing out.

## Permanent fix
- High-availability database with automatic failover.
- Alert on database reachability and connection errors, not only on 5xx.
- Graceful degradation in callers (queue writes, serve cached reads).
