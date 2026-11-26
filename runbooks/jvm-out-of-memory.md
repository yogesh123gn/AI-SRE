# JVM out of memory / memory leak

## Symptoms
- `java.lang.OutOfMemoryError: Java heap space` or `GC overhead limit exceeded` in logs.
- Container restarts with exit code 137 (OOMKilled); heap usage grows steadily between restarts.
- Long GC pauses causing latency spikes before the crash.

## Likely causes
- Memory leak (unbounded cache, listeners not removed, large static collections).
- Heap too small for the workload, or container limit lower than heap + metaspace + threads.
- A request that loads a huge result set into memory.

## Confirm
- `jvm_memory_used_bytes{area="heap"}` trend and GC time; container memory vs limit.
- Take a heap dump (`-XX:+HeapDumpOnOutOfMemoryError`) and look for the dominating objects.

## Mitigate now
- Restart affected instances and raise the memory limit temporarily.
- Roll back if the growth started with a deploy.

## Permanent fix
- Fix the leak; bound caches; stream large results; set `-Xmx` to ~75% of the container limit.
