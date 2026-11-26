# Shared helpers for fault scripts. Run scripts from Git Bash / any POSIX shell on the host.
DEPLOY_DIR="$(cd "$(dirname "$0")/.." && pwd)"
TOXI=${TOXIPROXY_URL:-http://localhost:8474}
COPILOT=${COPILOT_URL:-http://localhost:8080}
WEBHOOK_SECRET=${WEBHOOK_SECRET:-change-me}

toxic_add() { # proxy name type attributes-json
  curl -sf -X POST "$TOXI/proxies/$1/toxics" -H 'Content-Type: application/json' \
    -d "{\"name\":\"$2\",\"type\":\"$3\",\"stream\":\"downstream\",\"attributes\":$4}" >/dev/null \
    && echo "toxic $2 ($3) added to $1" || echo "failed to add toxic $2 to $1 (already present?)"
}

proxy_enabled() { # proxy true|false
  curl -sf -X POST "$TOXI/proxies/$1" -H 'Content-Type: application/json' -d "{\"enabled\":$2}" >/dev/null \
    && echo "proxy $1 enabled=$2"
}

post_change() { # service type description
  local ts; ts=$(date -u +%Y-%m-%dT%H:%M:%SZ)
  curl -s -m 3 -o /dev/null -w "change event -> copilot: HTTP %{http_code}\n" -X POST "$COPILOT/api/changes" \
    -H 'Content-Type: application/json' -H "Authorization: Bearer $WEBHOOK_SECRET" \
    -d "{\"service\":\"$1\",\"type\":\"$2\",\"description\":\"$3\",\"ts\":\"$ts\"}" \
    || echo "copilot not reachable; change event not recorded"
}
