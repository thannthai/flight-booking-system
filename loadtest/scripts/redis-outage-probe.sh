#!/usr/bin/env bash
# What does one client see for each kind of request while Redis is down? Same procedure before and after a fix.
# Usage: scripts/redis-outage-probe.sh <label> [stop|pause]
#   stop  = the Redis host is gone (connection refused / reset);  pause = hung peer (packets are black-holed)
set -uo pipefail
cd "$(dirname "$0")/.."
LABEL=${1:?label, e.g. before or after}; MODE=${2:-stop}
BASE=http://127.0.0.1:18080/api/v1
JAR=$(mktemp); OUT=$(mktemp -d); trap 'rm -rf "$JAR" "$OUT"' EXIT
PW=$(cat .runtime/password)
J='Content-Type: application/json'

TOKEN=$(curl -s -c "$JAR" -X POST "$BASE/auth/login" -H "$J" \
  -d "{\"email\":\"lt_user_9@loadtest.local\",\"password\":\"$PW\"}" | python3 -c 'import json,sys;print(json.load(sys.stdin)["data"]["accessToken"])')
SEAT=$(curl -s "$BASE/flights/2/seats" | python3 -c 'import json,sys;print([s["id"] for s in json.load(sys.stdin)["data"]["seats"] if s["status"]=="AVAILABLE"][-1])')
[ -n "$TOKEN" ] && [ -n "$SEAT" ] || { echo "setup failed"; exit 1; }

./lt.sh redis-$MODE >/dev/null 2>&1
sleep 2
probe() { # name, curl args...
  local name=$1; shift
  ( curl -s -m 150 -o "$OUT/$name.body" -w "%{http_code} %{time_total}" "$@" > "$OUT/$name.res" 2>/dev/null || echo "000 150" > "$OUT/$name.res" ) &
}
probe authenticated-get  "$BASE/bookings/my" -H "Authorization: Bearer $TOKEN"
probe hold-seats         -X POST "$BASE/bookings/hold-seats" -H "Authorization: Bearer $TOKEN" -H "$J" -d "{\"seatIds\":[$SEAT]}"
probe login              -X POST "$BASE/auth/login" -H "$J" -d "{\"email\":\"lt_user_10@loadtest.local\",\"password\":\"$PW\"}"
probe refresh            -X POST "$BASE/auth/refresh" -b "$JAR"
probe unknown-public-url "$BASE/flights/1/nope"
probe public-seat-map    "$BASE/flights/1/seats"
wait

echo "label=$LABEL mode=$MODE (Redis $MODE, one request of each kind sent at the same moment)"
printf '%-20s %-6s %-9s %s\n' request status seconds body
for n in authenticated-get hold-seats login refresh unknown-public-url public-seat-map; do
  read -r code secs < "$OUT/$n.res"
  printf '%-20s %-6s %-9s %s\n' "$n" "$code" "$secs" "$(head -c 110 "$OUT/$n.body" | tr '\n' ' ')"
done

./lt.sh redis-$([ "$MODE" = pause ] && echo unpause || echo start) >/dev/null 2>&1
T0=$(date +%s)
for _ in $(seq 1 90); do
  c=$(curl -s -o /dev/null -w '%{http_code}' -m 5 "$BASE/bookings/my" -H "Authorization: Bearer $TOKEN")
  [ "$c" = 200 ] && { echo "recovered: authenticated GET returned 200 again $(( $(date +%s) - T0 )) s after Redis came back"; break; }
  sleep 1
done
