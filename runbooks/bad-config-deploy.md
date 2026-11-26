# Bad configuration deployed

## Symptoms
- Errors start right after a deploy or config change event, often at 100% of requests on one code path.
- Logs show connection errors to a wrong host or port (`Connection refused`, `UnknownHostException`), invalid credentials, or startup errors about a property.
- Rollback of the config makes the errors stop immediately.

## Likely causes
- Wrong downstream URL, port or environment in a config value (e.g. `PAYMENTS_URL`).
- Missing or mistyped environment variable or secret.
- Feature or tuning values (timeouts, pool sizes) set to unsafe values.

## Confirm
- Diff the configuration of the current and previous version.
- Match the failing host/port in the logs with the config value.
- Check that the error started within minutes of the change event.

## Mitigate now
- Roll back to the previous configuration or version.
- If rollback is impossible, hot-fix the single bad value.

## Permanent fix
- Validate config at startup; make readiness checks call critical dependencies.
- Review config changes like code; canary deploys with automatic rollback on error rate.
