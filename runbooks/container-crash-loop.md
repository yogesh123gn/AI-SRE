# Container crash loop

## Symptoms
- Pod status `CrashLoopBackOff`; restarts counter climbing; service has fewer ready instances.
- Startup errors in logs right before each exit (missing config, failed migration, port in use).

## Likely causes
- Bad image or config in a new deploy; failing liveness probe; dependency unavailable at startup; OOM at startup.

## Confirm
- `kubectl describe pod` last state and exit code; logs of the previous container (`--previous`).

## Mitigate now
- Roll back the deploy; relax a wrong liveness probe; fix the missing secret.

## Permanent fix
- Readiness vs. liveness probes done right; startup validation; canary deploys.
