#!/usr/bin/env bash
# Usage: fault-db-latency.sh <orders|payments|inventory> [ms]
set -euo pipefail
. "$(dirname "$0")/_common.sh"
toxic_add "${1:?service short name}_db" db_latency latency "{\"latency\":${2:-500},\"jitter\":50}"
