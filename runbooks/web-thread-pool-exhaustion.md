# Web server thread pool exhaustion

## Symptoms
- Requests queue or time out at the load balancer; `tomcat_threads_busy_threads` equals the maximum.
- Health checks fail intermittently even though CPU is low.
- Thread dumps show most request threads blocked on a remote call or a lock.

## Likely causes
- A slow dependency with no or long timeouts holds every request thread.
- Synchronous calls in a hot path; a lock held across I/O.

## Confirm
- Thread dump: count threads by top frame (socket read, `HikariPool.getConnection`, lock wait).
- Correlate with dependency latency.

## Mitigate now
- Lower downstream timeouts or open the circuit breaker to free threads.
- Scale out to add capacity while the dependency recovers.

## Permanent fix
- Timeouts and bulkheads per dependency; consider async/virtual threads for I/O-bound endpoints.
