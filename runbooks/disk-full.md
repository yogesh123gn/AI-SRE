# Disk full

## Symptoms
- Write errors: `No space left on device`; database refuses writes; log shipping stops.
- Node condition `DiskPressure`; pods evicted.

## Likely causes
- Log files or temp files not rotated; database WAL or table bloat; retained Kafka segments.

## Confirm
- `df -h` and `du` on the volume; filesystem usage metrics trend.

## Mitigate now
- Delete or compress old logs and temp files; extend the volume; lower retention.

## Permanent fix
- Log rotation, retention limits, disk usage alerts at 80%, autoscaling storage.
