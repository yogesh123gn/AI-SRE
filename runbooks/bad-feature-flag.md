# Feature flag turned on with a problem

## Symptoms
- Errors or latency start right after a flag change, often only for a subset of users or requests.
- No deploy at that time, but a flag-change event exists.

## Likely causes
- Untested code path behind the flag; the flag enables a heavy query or a new dependency.

## Confirm
- Flag audit log vs. error start time; error rate split by flag variant.

## Mitigate now
- Turn the flag off.

## Permanent fix
- Gradual rollouts with automatic kill switch on error rate; test both flag states.
