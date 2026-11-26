# CPU saturation or throttling

## Symptoms
- Latency rises across all endpoints; CPU usage at the container limit; `container_cpu_cfs_throttled_seconds_total` increasing.
- Long GC pauses when the JVM is starved of CPU.

## Likely causes
- Traffic growth; an inefficient code path (regex, serialization, tight loop) from a deploy; CPU limit too low.

## Confirm
- CPU and throttling metrics per instance; a CPU profile or thread dump of hot threads.

## Mitigate now
- Scale out; raise the CPU limit; roll back a deploy that introduced the hot path.

## Permanent fix
- Profile and fix the hot path; autoscaling on CPU; right-size limits.
