# Load and concurrency tests

Measurement tooling for the booking backend: an isolated Docker stack, k6 scenarios, correctness invariants and
Prometheus/Grafana. It answers three questions with numbers instead of claims:

1. **Is a contested seat ever double-allocated?** (correctness under concurrency)
2. **How much traffic does one small backend instance carry, and where does it bend?** (capacity)
3. **What do customers see when Redis fails?** (degradation)

> The numbers are **relative evidence from one laptop**, not production capacity. They depend on the machine, the
> container limits below and JVM warm-up. Quote them together with that context. Payment-provider (payOS) calls and
> webhooks are **not** exercised: creating a payment link calls payOS over the network and these runs never do.

## Stack

`docker-compose.yml` (project `flightlt`) is separate from the development compose file: its own volumes, no host
ports for PostgreSQL/Redis, so it never touches a development database.

| Service | Limit (default) | Notes |
| --- | --- | --- |
| backend | 2 CPU, 1 GB, `MaxRAMPercentage=70` | built from `backend/Dockerfile`, default Spring profile |
| postgres 17 | 2 CPU, 1 GB | |
| redis 7 | 1 CPU, 256 MB | |
| k6 | 3 CPU, 3 GB | `docker compose --profile k6`, run through `lt.sh` |
| prometheus / grafana | – | Prometheus scrapes every 1 s; Grafana at <http://localhost:13000> |

Deliberate deviations from the deployed defaults (all in `docker-compose.yml`): `show-sql=false` (the default profile
logs every statement), **rate limiting off** (all k6 VUs share one client address; the limiter has its own scenario),
2-hour access tokens (logins happen once in setup), Actuator on a separate management port 8081 exposing `health` and
`prometheus` only. Hikari pool size (10) and hold TTL (900 s) are at today's defaults but overridable, so a tuning run
changes exactly one thing.

## Usage

```sh
cd loadtest
./lt.sh up                       # build + start (first build downloads Maven dependencies)
./lt.sh seed 1000 200            # 1000 users, 200 browse flights (36k seats) + race flight LT9000
./lt.sh warmup                   # after a backend (re)start, so measured runs start on a JIT-warmed JVM
./lt.sh reset                    # before every scenario: drop bookings, free seats, flush Redis
./lt.sh run last-seat-race.js VUS=1000 ROUNDS=10
./lt.sh invariants               # exit 1 on any correctness violation
./lt.sh down -v
```

`lt.sh run` saves the k6 log and summary JSON to `results/` (git-ignored) and prints server-side numbers for exactly
the measured window (setup logins excluded). The seed generates a throwaway password and JWT secret into
`.runtime/` (git-ignored); nothing secret is committed.

| Scenario | What it shows |
| --- | --- |
| `last-seat-race.js` | N distinct users hit one seat at the same instant, `ROUNDS` times. Exactly one winner per round, every other contender a clean 409, never a 5xx. With `HOLD_TTL=10` (after `./lt.sh restart-backend LT_HOLD_TTL=10`): the hold expires, exactly one new winner emerges, books it, nobody can hold it afterwards. |
| `funnel.js` | browse → hold → book → cancel with ramping virtual users |
| `mixed.js` | ~90% reads / ~10% booking funnel at stepped arrival rates; per-plateau latency, achieved rate, errors |
| `redis-chaos.js` (`scripts/redis-chaos.sh`) | Redis stopped mid-run; hold latency/status per phase plus a read probe |
| `rate-limit.js` | with the limiter on, abuse gets 429, never 5xx |
| `scripts/scheduler-drain.sh` | how fast expired unpaid bookings free their seats |

## Correctness invariants (`seed/invariants.sql` + Redis check)

After every run: no seat has two active tickets; every BOOKED seat has exactly one; no active ticket sits on a
non-BOOKED seat; cancelled bookings keep no pending ticket; HELD seats have owner and deadline; every live HELD seat's
Redis lease belongs to the same user. A latency figure without these passing is not a result.

## Reading the numbers

- **k6 latency is what a client feels; "server-side" latency is time inside Spring.** The gap is queueing in
  Tomcat's accept queue and 200-thread pool.
- Prometheus `increase()` extrapolates at window edges; exact outcome counts come from k6.
- Run-to-run variance is large (tail percentiles at the same rate varied several-fold between consecutive runs), so
  repeat runs and quote ranges. Run `./lt.sh warmup` after a restart; its effect was not isolated.
- The scenarios hold the backend at 2 CPUs; the same 2 CPUs also run the JIT and GC, so heap, GC and CPU limits move
  the knee.

See `RESULTS.md` for the recorded runs.
