#!/usr/bin/env bash
# Deploys payments v2-pool with a 2-connection pool, then slows its DB so requests queue for connections.
set -euo pipefail
. "$(dirname "$0")/_common.sh"
"$(dirname "$0")/deploy.sh" payments-service v2-pool HIKARI_MAX=2
toxic_add payments_db db_latency latency '{"latency":300,"jitter":50}'
echo "tip: raise load with LOADGEN_CONCURRENCY=12 docker compose --profile demo up -d loadgen"
