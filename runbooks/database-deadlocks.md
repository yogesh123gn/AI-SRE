# Database deadlocks

## Symptoms
- Intermittent 5xx with `PSQLException: ERROR: deadlock detected` or `CannotAcquireLockException`.
- Errors cluster on endpoints that update several rows or tables in one transaction.

## Likely causes
- Two code paths lock the same rows in different order.
- Long transactions that hold locks while calling remote services.

## Confirm
- Database log entries `deadlock detected` with the two statements involved.
- Correlate with a deploy that changed transaction boundaries or update order.

## Mitigate now
- Retry the transaction on deadlock (safe only for idempotent operations).
- Roll back the change that introduced the new locking pattern.

## Permanent fix
- Lock rows in a consistent order; keep transactions short; never call remote services inside a transaction.
