#!/usr/bin/env bash
# Usage: fault-slow-downstream.sh [ms]  — slows orders -> payments calls (default 2500 ms, above orders' 2 s read timeout)
set -euo pipefail
. "$(dirname "$0")/_common.sh"
toxic_add payments_http slow_downstream latency "{\"latency\":${1:-2500},\"jitter\":200}"
