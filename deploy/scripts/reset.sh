#!/usr/bin/env bash
# Removes all toxics, re-enables all proxies and rolls every service back to v1.
set -uo pipefail
. "$(dirname "$0")/_common.sh"
curl -sf -X POST "$TOXI/reset" >/dev/null && echo "toxiproxy reset"
(cd "$DEPLOY_DIR" && LOADGEN_CONCURRENCY=4 docker compose --profile demo up -d loadgen >/dev/null 2>&1) && echo "load back to normal"
for svc in orders-service payments-service inventory-service; do
  if [ -s "$DEPLOY_DIR/env/$svc.env" ] && ! grep -qx 'APP_VERSION=v1' "$DEPLOY_DIR/env/$svc.env"; then
    "$(dirname "$0")/deploy.sh" "$svc" v1
  fi
done
