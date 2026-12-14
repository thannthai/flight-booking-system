#!/usr/bin/env bash
# Driver for the isolated load-test stack. Usage: ./lt.sh <command> [args]
#   up                      build + start postgres, redis, backend, prometheus, grafana; wait for health
#   seed [users] [flights]  rebuild data (default 1000 users, 200 flights); creates a throwaway password
#   reset                   drop all bookings, free every seat, flush Redis
#   run <script.js> [env…]  run a k6 script (KEY=value pairs become k6 env); saves summary to results/
#   warmup                  discard-run of mixed traffic so the JVM is warm; do this after every backend restart
#   pgstats [n]             top n statements by total time and by calls since the last pgstats-reset
#   invariants              check data invariants in PostgreSQL and lease ownership in Redis (exit 1 on violation)
#   snapshot <seconds>      print key server-side numbers from Prometheus for the last <seconds>
#   restart-backend [KEY=V] recreate the backend with env overrides (e.g. LT_HOLD_TTL=10)
#   down [-v]               stop the stack (-v also deletes its volumes)
set -euo pipefail
cd "$(dirname "$0")"
DC=(docker compose -f docker-compose.yml)
RUNTIME=.runtime
mkdir -p "$RUNTIME" results
# Per-checkout JWT secret for the throwaway stack (kept out of the repo so the secret scan stays clean).
[ -f "$RUNTIME/jwt-secret" ] || python3 -c 'import base64,os;print(base64.b64encode(os.urandom(48)).decode(),end="")' > "$RUNTIME/jwt-secret"
export LT_JWT_SECRET; LT_JWT_SECRET=$(cat "$RUNTIME/jwt-secret")
# Backend overrides chosen with restart-backend persist here, so every later invocation computes the same
# compose configuration (otherwise compose would silently recreate the backend with different settings).
if [ -f "$RUNTIME/overrides.env" ]; then set -a; . "$RUNTIME/overrides.env"; set +a; fi

psql_exec() { "${DC[@]}" exec -T postgres psql -U postgres -d flight_booking -v ON_ERROR_STOP=1 "$@"; }

wait_backend() {
  echo -n "waiting for backend health"
  for _ in $(seq 1 90); do
    if curl -fs http://127.0.0.1:18081/actuator/health >/dev/null 2>&1 \
       && curl -fs http://127.0.0.1:18080/api/v1/airports >/dev/null 2>&1; then echo " ok"; return 0; fi
    echo -n "."; sleep 2
  done
  echo " TIMEOUT"; "${DC[@]}" logs --tail 40 backend; exit 1
}

cmd=${1:-help}; shift || true
case "$cmd" in
  up)
    # NO_BUILD=1 starts whatever image flightlt-backend:latest currently is (e.g. a retagged baseline).
    "${DC[@]}" up -d $([ "${NO_BUILD:-0}" = 1 ] && echo --no-build || echo --build) postgres redis backend prometheus grafana
    "${DC[@]}" restart prometheus >/dev/null   # bind-mounted config changes are only read on start
    wait_backend ;;
  restart-backend)
    # forget the previous overrides (they were sourced and exported at the top of this script)
    if [ -f "$RUNTIME/overrides.env" ]; then while IFS='=' read -r k _; do [ -n "$k" ] && unset "$k"; done < "$RUNTIME/overrides.env"; fi
    : > "$RUNTIME/overrides.env"
    for kv in "$@"; do printf '%s\n' "$kv" >> "$RUNTIME/overrides.env"; export "$kv"; done
    echo "backend overrides now: ${*:-none (defaults)}"
    "${DC[@]}" up -d --force-recreate --no-deps backend
    wait_backend ;;
  seed)
    users=${1:-1000}; flights=${2:-200}
    # Random per-seed password: never written to the repo (gitleaks) – only to the ignored .runtime/.
    pw="Lt$(python3 -c 'import secrets; print(secrets.token_hex(8))')!Aa"
    hash=$(docker run --rm httpd:2.4-alpine htpasswd -nbBC 10 x "$pw" | cut -d: -f2 | sed 's/^\$2y\$/$2a$/')
    printf '%s' "$pw" > "$RUNTIME/password"; chmod 600 "$RUNTIME/password"
    psql_exec -v users="$users" -v flights="$flights" -v hash="$hash" < seed/seed.sql
    "${DC[@]}" exec -T redis redis-cli FLUSHALL >/dev/null
    echo "seeded; throwaway password stored in loadtest/.runtime/password" ;;
  reset)
    psql_exec < seed/reset.sql
    "${DC[@]}" exec -T redis redis-cli FLUSHALL >/dev/null
    echo "reset done" ;;
  run)
    script=$1; shift
    [ -f "$RUNTIME/password" ] || { echo "run ./lt.sh seed first"; exit 1; }
    name=$(basename "$script" .js)
    stamp=$(date +%Y%m%d-%H%M%S)
    run_name="$name-$stamp"
    envargs=()
    for kv in "$@"; do envargs+=(-e "$kv"); done
    [ "${PGSTATS:-1}" = 1 ] && { "$0" pgstats-reset >/dev/null 2>&1 || true; }
    k6rc=0   # k6 exits 99 when a threshold fails; still take the server snapshot, then pass the code on
    LT_PASSWORD=$(cat "$RUNTIME/password") "${DC[@]}" --profile k6 run --rm --no-deps \
      -e LT_PASSWORD -e "RUN_NAME=$run_name" ${envargs[@]+"${envargs[@]}"} \
      k6 run --quiet "/scripts/$script" 2>&1 | tee "results/$run_name.log" || k6rc=$?
    start=$(grep -o 'LT_WINDOW_START=[0-9]*' "results/$run_name.log" | head -1 | cut -d= -f2 || true)
    end=$(grep -o 'LT_WINDOW_END=[0-9]*' "results/$run_name.log" | tail -1 | cut -d= -f2 || true)
    if [ -n "${start:-}" ] && [ -n "${end:-}" ]; then
      secs=$(( (end - start) / 1000 + 2 ))
      sleep 3   # let the last 1 s scrape land
      "$0" snapshot "$secs" $(( end / 1000 + 2 )) 2>&1 | tee "results/$run_name.server.txt"
    else
      echo "(no measured-window markers found; skipping server-side snapshot)"
    fi
    [ "${PGSTATS:-1}" = 1 ] && { "$0" pgstats 8 2>&1 | tee "results/$run_name.pgstats.txt" || true; }
    echo "k6 exit code: $k6rc (0 = every threshold passed)"
    exit "$k6rc" ;;
  pgstats-mode)
    # on|off without restarting PostgreSQL: latency runs use off (tracking costs capacity on 2 CPUs), profiling runs on.
    mode=${1:?on|off}; [ "$mode" = on ] && track=all || track=none
    psql_exec -q -c "ALTER SYSTEM SET pg_stat_statements.track = '$track'" -c "SELECT pg_reload_conf()" >/dev/null
    echo "pg_stat_statements.track = $track" ;;
  pgstats-reset)
    psql_exec -q -c "CREATE EXTENSION IF NOT EXISTS pg_stat_statements" -c "SELECT pg_stat_statements_reset()" >/dev/null
    echo "pg_stat_statements reset" ;;
  pgstats)
    n=${1:-10}
    echo "-- top $n statements by total execution time (ms), with calls and mean ms --"
    psql_exec -A -F ' | ' -c "SELECT round(total_exec_time::numeric,0) AS total_ms, calls, round(mean_exec_time::numeric,3) AS mean_ms, rows,
      left(regexp_replace(query, '\s+', ' ', 'g'), 110) AS query
      FROM pg_stat_statements WHERE query NOT ILIKE '%pg_stat_statements%' ORDER BY total_exec_time DESC LIMIT $n"
    echo "-- top $n statements by calls --"
    psql_exec -A -F ' | ' -c "SELECT calls, round(total_exec_time::numeric,0) AS total_ms, round(mean_exec_time::numeric,3) AS mean_ms,
      left(regexp_replace(query, '\s+', ' ', 'g'), 110) AS query
      FROM pg_stat_statements WHERE query NOT ILIKE '%pg_stat_statements%' ORDER BY calls DESC LIMIT $n"
    psql_exec -At -c "SELECT 'total statements executed: ' || sum(calls) FROM pg_stat_statements WHERE query NOT ILIKE '%pg_stat_statements%'" ;;
  explain)
    # explain <sql file>: EXPLAIN (ANALYZE, BUFFERS) a statement from a file
    psql_exec < "$1" ;;
  warmup)
    # A freshly started JVM (interpreter, cold JIT, empty caches) can be 10x slower; measured runs start warm.
    "$0" reset >/dev/null
    "$0" run mixed.js RATES=300,500 STEP_SECONDS=30 MAX_VUS=400 >/dev/null 2>&1 || true
    "$0" reset >/dev/null
    echo "warmup done" ;;
  invariants)
    rc=0
    out=$(psql_exec -At -F ' | ' < seed/invariants.sql)
    if [ -n "$out" ]; then echo "PostgreSQL invariant violations:"; echo "$out"; rc=1; else echo "PostgreSQL invariants: 0 violations"; fi
    # Every live HELD seat must have its Redis lease owned by the same user.
    pairs=$(psql_exec -At -F ' ' -c "SELECT id, held_by_user FROM flight_seats WHERE status='HELD' AND held_until > clock_timestamp()")
    mism=$(printf '%s\n' "$pairs" | "${DC[@]}" exec -T redis sh -c '
      m=0; n=0
      while read -r id uid; do
        [ -z "$id" ] && continue; n=$((n+1))
        v=$(redis-cli GET "hold:seat:$id")
        case "$v" in "$uid":*) ;; *) m=$((m+1)); echo "lease mismatch seat=$id db_user=$uid redis=$v" >&2;; esac
      done
      echo "$m/$n"')
    echo "Redis lease owner mismatches (mismatched/live HELD): $mism"
    # Reverse direction: a hold:seat:* key with no live HELD row of the same user is an orphan (e.g. SET NX landed but
    # its reply timed out and the request rolled back). It makes an AVAILABLE seat unholdable until the key expires.
    live=$(psql_exec -At -F ' ' -c "SELECT id, held_by_user FROM flight_seats WHERE status='HELD' AND held_until > clock_timestamp()")
    orphans=$({ printf 'LIVE\n%s\n' "$live"; "${DC[@]}" exec -T redis sh -c 'for k in $(redis-cli --scan --pattern "hold:seat:*"); do echo "$k $(redis-cli get "$k")"; done' | sed 's/^/KEY /'; } | python3 -c '
import sys
live={}; keys=[]
section=None
for line in sys.stdin:
    line=line.rstrip("\n")
    if line=="LIVE": section="live"; continue
    if section=="live" and line and not line.startswith("KEY "):
        a,b=line.split(); live[a]=b
    elif line.startswith("KEY "):
        _,k,v=line.split(" ",2); keys.append((k.split(":")[-1], v.split(":")[0]))
orph=[k for k in keys if live.get(k[0])!=k[1]]
print(len(orph), "/", len(keys))
for o in orph[:10]: print("orphan lease seat=%s redis_owner=%s db_owner=%s"%(o[0],o[1],live.get(o[0])), file=sys.stderr)')
    echo "Orphan Redis leases (no live HELD row of the same user) (orphans/total leases): $orphans"
    [ "${orphans%% *}" = "0" ] || rc=1
    [ "${mism%%/*}" = "0" ] || rc=1
    exit $rc ;;
  snapshot)
    # snapshot <seconds> [end-epoch-seconds]   window = [end-seconds, end]
    secs=${1:-120}; end=${2:-$(date +%s)}
    prom_q() { curl -fsG http://127.0.0.1:19090/api/v1/query --data-urlencode "query=$1" --data-urlencode "time=$end" | python3 -c '
import json,sys
r=json.load(sys.stdin)["data"]["result"]
if not r: print("   (no data)")
for x in r:
    print("  ", {k:v for k,v in x["metric"].items() if k not in ("__name__","job","instance","pool")}, round(float(x["value"][1]),4))'; }
    w="${secs}s"
    echo "-- server-side numbers for the ${secs}s measured window ending $(date -r "$end" '+%H:%M:%S') --"
    echo "Hikari active, max (pool max = 10 unless LT_HIKARI_MAX):"; prom_q "max_over_time(hikaricp_connections_active[$w])"
    echo "Hikari waiting for a connection, max:";                    prom_q "max_over_time(hikaricp_connections_pending[$w])"
    echo "Hikari acquire time p95 / max (s):"
    prom_q "histogram_quantile(0.95, sum by (le) (rate(hikaricp_connections_acquire_seconds_bucket[$w])))"
    prom_q "max_over_time(hikaricp_connections_acquire_seconds_max[$w])"
    echo "Backend CPU, max / avg (fraction of the container limit):"
    prom_q "max_over_time(process_cpu_usage[$w])"; prom_q "avg_over_time(process_cpu_usage[$w])"
    echo "Tomcat busy threads, max:";                                prom_q "max_over_time(tomcat_threads_busy_threads[$w])"
    echo "JVM heap used, max (MiB):";                                prom_q "max_over_time(sum(jvm_memory_used_bytes{area=\"heap\"})[$w:1s]) / 1048576"
    echo "Redis (Lettuce) command p95 (s):"
    prom_q "histogram_quantile(0.95, sum by (le) (rate(lettuce_command_completion_seconds_bucket[$w])))"
    echo "Server-side p95 by endpoint (s) -- time inside Spring only, excludes Tomcat queueing:"
    prom_q "histogram_quantile(0.95, sum by (le, uri) (rate(http_server_requests_seconds_bucket{uri!~\"/actuator.*\"}[$w])))"
    echo "Responses by status (approximate: Prometheus increase() extrapolates; use k6 counts for exact):"
    prom_q "sum by (status) (increase(http_server_requests_seconds_count{uri!~\"/actuator.*\"}[$w]))"
    echo "Errors by ErrorCode (approximate):";                       prom_q "sum by (code) (increase(app_errors_total[$w]))" ;;
  psql)        psql_exec "$@" ;;
  redis-stop)  "${DC[@]}" stop redis ;;
  redis-pause) "${DC[@]}" pause redis ;;
  redis-unpause) "${DC[@]}" unpause redis ;;
  redis-start) "${DC[@]}" start redis ;;
  down)
    "${DC[@]}" --profile k6 down "$@" ;;
  *)
    sed -n '2,12p' "$0" ;;
esac
