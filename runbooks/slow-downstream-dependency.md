# Slow downstream dependency

## Symptoms
- High p95 latency on a caller service while the dependency's own error rate looks normal.
- Logs on the caller: `ResourceAccessException: I/O error on POST request ... Read timed out`, `SocketTimeoutException`.
- Caller 5xx once latency exceeds its read timeout; caller threads pile up waiting.

## Likely causes
- Network latency or packet loss between caller and dependency.
- The dependency is overloaded or itself waiting on something slow (its database, a third party).
- A timeout setting was raised or lowered by a recent change.

## Confirm
- Compare caller-side latency of the downstream call with the dependency's server-side latency; a gap means the network or a proxy.
- Check the dependency's saturation (CPU, threads, pool) and its own dependencies.
- Check recent changes to timeouts, client libraries or network config.

## Mitigate now
- Fail fast: lower the caller timeout or open a circuit breaker so callers stop piling up.
- Shed or rate-limit traffic to the dependency; scale it out if it is overloaded.
- Fix or route around the slow network path.

## Permanent fix
- Timeouts, circuit breakers and bulkheads on every remote call.
- SLOs and latency alerts per dependency; propagate deadlines.
- Async or cached paths for non-critical calls.
