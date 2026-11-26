# Kafka consumer lag

## Symptoms
- Consumer group lag grows steadily; downstream data arrives late.
- Frequent rebalances in consumer logs (`Revoking previously assigned partitions`).

## Likely causes
- Processing per record got slower (slow database, slow remote call).
- Consumer crashes or exceeds `max.poll.interval.ms`, causing rebalance loops.
- Traffic spike beyond the consumer group's throughput; too few partitions.

## Confirm
- Lag per partition (one hot partition means key skew); processing time per record.
- Rebalance frequency and consumer errors.

## Mitigate now
- Scale consumers up to the partition count; fix the slow step; skip poison messages to a DLT.

## Permanent fix
- Capacity planning for peak; alert on lag; idempotent consumers so replays are safe.
