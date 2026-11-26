#!/usr/bin/env bash
# Usage: deploy.sh <service> <version> [KEY=VALUE ...]
#   deploy.sh payments-service v2-npe DEMO_FAULT_MODE=npe
#   deploy.sh payments-service v1            # roll back (clears overrides)
set -euo pipefail
. "$(dirname "$0")/_common.sh"
svc=${1:?service}; version=${2:?version}; shift 2
envfile="$DEPLOY_DIR/env/$svc.env"
{ echo "APP_VERSION=$version"; for kv in "$@"; do echo "$kv"; done; } > "$envfile"
echo "deploying $svc $version with: $*"
(cd "$DEPLOY_DIR" && docker compose --profile demo up -d --no-deps "$svc")
post_change "$svc" deploy "Deployed $svc $version${*:+ ($*)}"
