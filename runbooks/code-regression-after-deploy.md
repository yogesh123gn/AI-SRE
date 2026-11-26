# Code regression after a deploy (exceptions such as NullPointerException)

## Symptoms
- 5xx rate rises within minutes of a new version going live.
- New exception signature in the logs that did not exist before the deploy, e.g. `java.lang.NullPointerException` in a controller or service method.
- Callers of the service fail too; their logs show 500 responses from it.

## Likely causes
- Bug in the new code path: unchecked null, wrong mapping, unhandled input.
- Incompatible change in a library or a contract with another service.
- Data the new code did not expect (old records, other locales or countries).

## Confirm
- Compare error rate per version label; check the first occurrence of the exception against the deploy time.
- Read the stack trace's top frame in the service's own package.
- Verify the previous version did not log the same exception.

## Mitigate now
- Roll back to the previous version.
- If only a feature is affected, disable it with a feature flag.

## Permanent fix
- Fix the bug and add a regression test with the failing input.
- Canary releases with automatic rollback on error rate; alert on new exception signatures after deploys.
