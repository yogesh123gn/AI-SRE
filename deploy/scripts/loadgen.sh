#!/bin/sh
# Runs inside the loadgen container: CONCURRENCY parallel loops posting orders.
CONCURRENCY=${CONCURRENCY:-4}
TARGET=${TARGET:-http://orders-service:8080/orders}
echo "loadgen: $CONCURRENCY workers -> $TARGET"
worker() {
  while true; do
    curl -s -o /dev/null -m 5 -X POST "$TARGET" -H 'Content-Type: application/json' \
      -d '{"sku":"SKU-1","qty":1,"amount":19.99,"country":"US"}'
    sleep 0.2
  done
}
i=0
while [ $i -lt "$CONCURRENCY" ]; do worker & i=$((i+1)); done
wait
