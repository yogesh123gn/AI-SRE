#!/usr/bin/env bash
# Usage: fault-db-down.sh <orders|payments|inventory>   — cuts the service's DB connection
set -euo pipefail
. "$(dirname "$0")/_common.sh"
proxy_enabled "${1:?service short name}_db" false
