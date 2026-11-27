#!/usr/bin/env bash
# Deploys payments v2-pool with a 2-connection pool, waits until it is healthy (its connections are open),
# then slows its DB so requests queue for connections. Adding latency before startup would make the service
# fail to connect at all (a different fault).
set -euo pipefail
. "$(dirname "$0")/_common.sh"
"$(dirname "$0")/deploy.sh" payments-service v2-pool HIKARI_MAX=2
echo "waiting for payments-service to become healthy..."
for _ in $(seq 1 90); do
  curl -s -m 2 http://localhost:8082/actuator/health | grep -q '"UP"' && break
  sleep 2
done
toxic_add payments_db db_latency latency '{"latency":300,"jitter":50}'
echo "raising load so requests queue for the 2 connections"
(cd "$DEPLOY_DIR" && LOADGEN_CONCURRENCY=${LOADGEN_CONCURRENCY:-12} docker compose --profile demo up -d loadgen)
