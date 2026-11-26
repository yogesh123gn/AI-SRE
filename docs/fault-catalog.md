# Fault catalog

The five faults the demo environment can inject. Each one has a known root cause, which is what makes the copilot's answers measurable (see `eval/`).

Topology: `orders-service` → `payments-service`, `inventory-service` (REST). Each service has its own database on a shared Postgres, reached through Toxiproxy (`orders_db`, `payments_db`, `inventory_db`). Orders reaches payments through the `payments_http` proxy, so the call can be slowed down.

Reset everything with `deploy/scripts/reset.sh`.

## 1. DB connection pool exhaustion (payments)

| | |
|---|---|
| Inject | `deploy/scripts/fault-pool-exhaustion.sh` (deploys payments `v2-pool` with `HIKARI_MAX=2`, adds 300 ms latency on `payments_db`) |
| Symptoms | `DbPoolSaturated` (hikaricp pending > 5), then `HighLatencyP95` and `HighErrorRate` on payments and orders. Logs: `SQLTransientConnectionException: payments-pool - Connection is not available, request timed out` |
| Root cause | Pool sized too small for the load after a deploy, made worse by slow queries |
| Mitigate now | Roll back the deploy (`deploy.sh payments-service v1`) or raise the pool size |
| Permanent fix | Size the pool from measured concurrency × query time; alert on pending connections; load-test config changes |

## 2. Slow downstream (payments as seen from orders)

| | |
|---|---|
| Inject | `deploy/scripts/fault-slow-downstream.sh` (2.5 s latency on `payments_http`) |
| Symptoms | `HighLatencyP95` on orders; orders 5xx from `ResourceAccessException: Read timed out` once latency exceeds orders' 2 s read timeout. Payments itself looks healthy |
| Root cause | Slow dependency (network or payments overloaded) |
| Mitigate now | Fail fast / degrade (circuit breaker), shed load, fix the network path |
| Permanent fix | Timeouts + circuit breaker + bulkhead on downstream calls; SLOs per dependency |

## 3. Bad config deploy (orders)

| | |
|---|---|
| Inject | `deploy/scripts/deploy.sh orders-service v2-badconfig PAYMENTS_URL=http://payments-service:9999` |
| Symptoms | `HighErrorRate` on orders right after a change event. Logs: `ResourceAccessException ... Connection refused` to payments |
| Root cause | Wrong downstream URL shipped in config |
| Mitigate now | Roll back the config (`deploy.sh orders-service v1`) |
| Permanent fix | Validate config at startup (readiness check calls dependencies), config review, canary deploys |

## 4. NullPointerException after deploy (payments)

| | |
|---|---|
| Inject | `deploy/scripts/deploy.sh payments-service v2-npe DEMO_FAULT_MODE=npe` |
| Symptoms | `HighErrorRate` on payments and orders right after a change event. Logs: `NullPointerException ... PaymentController.normalizeCurrency` |
| Root cause | Code bug in the new version (currency lookup returns null) |
| Mitigate now | Roll back to v1 |
| Permanent fix | Fix the null handling, add a test, canary + automatic rollback on error rate |

## 5. Database down (inventory)

| | |
|---|---|
| Inject | `deploy/scripts/fault-db-down.sh inventory` |
| Symptoms | `HighErrorRate` on inventory and orders. Logs: `Connection refused` / `CannotGetJdbcConnectionException` |
| Root cause | Inventory's database unreachable |
| Mitigate now | Restore the DB / network path; fail over if a replica exists |
| Permanent fix | HA database, connection health alerts, graceful degradation in orders |

## Incident lifecycle (reference)

Detect (alert fires) → triage (who, how bad) → diagnose (root cause) → mitigate (stop the bleeding, usually rollback) → resolve (alert clears) → postmortem (permanent fix). MTTR = time from detection to resolution; the copilot targets the *diagnose* step.
