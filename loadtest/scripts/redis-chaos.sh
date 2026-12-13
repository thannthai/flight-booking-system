#!/usr/bin/env bash
# Stops Redis PHASE seconds into a k6 hold-traffic run and restarts it PHASE seconds later.
set -euo pipefail
cd "$(dirname "$0")/.."
PHASE=${PHASE:-30}
./lt.sh run redis-chaos.js "PHASE=$PHASE" "VUS=${VUS:-20}" &
K6=$!
# k6 logs in every user first; the script prints "chaos-ready" at the end of setup, which is the time origin.
until docker logs "$(docker ps -q --filter name=flightlt-k6 | head -1)" 2>&1 | grep -q "chaos-ready"; do sleep 1; done
sleep "$PHASE";  echo "[chaos] stopping redis";  ./lt.sh redis-stop
sleep "$PHASE";  echo "[chaos] starting redis";  ./lt.sh redis-start
wait "$K6" || true
