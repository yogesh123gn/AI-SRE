# Third-party API rate limiting

## Symptoms
- HTTP 429 `Too Many Requests` from an external API (payment gateway, email, maps); errors grow with traffic.
- Retries make it worse; latency rises due to backoff.

## Likely causes
- Traffic above the contracted quota; a retry storm; a new feature calling the API in a loop.

## Confirm
- Count 429 responses and the `Retry-After` header; compare call volume with the quota.

## Mitigate now
- Throttle outgoing calls, honour `Retry-After`, disable the feature that floods the API, ask the provider for a temporary quota increase.

## Permanent fix
- Client-side rate limiter and caching; batch requests; quota alerts.
