# Cache unavailable or cache stampede

## Symptoms
- Redis/cache connection errors, or cache hit ratio drops to near zero.
- Database load and latency jump at the same time; possible pool exhaustion downstream.

## Likely causes
- Cache node down or evicting; mass key expiry at the same time; cache flushed by a deploy.

## Confirm
- Cache hit ratio and evictions; cache connection errors; database QPS spike aligned in time.

## Mitigate now
- Restore the cache; rate-limit the hot endpoint; serve stale data where allowed.

## Permanent fix
- Jittered TTLs, request coalescing, cache warm-up on deploy, highly available cache.
