# Recorded results

Single laptop (Apple silicon, Docker Desktop 8 CPU / 10.7 GB). Containers: backend 2 CPU / 1 GB, PostgreSQL 2 CPU /
1 GB, Redis 1 CPU, k6 3 CPU. Default Spring profile, rate limit **off** (except where stated), `show-sql` off, Hikari
pool 10, hold TTL 900 s unless stated (the expiry rounds in section 1 use 10 s). Backend built from `backend/Dockerfile` (JDK 21), JVM `MaxRAMPercentage=70`.
Run on 2026-12-13. These are relative numbers for one machine, **not production capacity**. payOS calls and webhooks
are not exercised. After every run `./lt.sh invariants` reported **0 violations** (PostgreSQL) and **0 Redis lease
mismatches**.

## 1. Last-seat race (correctness under contention)

Distinct users, one seat each round, all requests released at the same instant (`last-seat-race.js`).

| Run | Contenders × rounds | Winners | Clean 409 losers | Other statuses / 5xx | hold-seats p95 (client) |
| --- | --- | --- | --- | --- | --- |
| 1 | 200 × 1 | 1 / 1 | 199 | 0 | 1.38 s |
| 2 | 1000 × 1 | 1 / 1 | 999 | 0 | 2.08 s |
| 3 | 1000 × 10 | 10 / 10 | 9 990 | 0 | 1.99 s |
| 4 | 1000 × 10 | 10 / 10 | 9 990 | 0 | 1.68 s |
| 5 | 1000 × 5 | 5 / 5 | 4 995 | 0 | 0.83 s |
| 6 | 200 × 5 | 5 / 5 | 995 | 0 | 0.28 s |
| 7 | 200 × 5 | 5 / 5 | 995 | 0 | 0.51 s |

Total: 37 contested seats and about 28 200 contender requests in this table (plus 4 seats in the expiry rounds below), exactly one winner per seat every time.

Expiry/booking rounds (backend `LT_HOLD_TTL=10`, 200 contenders): the hold TTL was verified to bind
(`ttlSeconds ≤ 10`); after expiry exactly **1** new winner (199 clean refusals), that winner booked successfully
(`201`), the other 199 were refused while it held the seat, and 200/200 were refused once the seat was BOOKED. The
independent seat-map read ended `BOOKED`.

What the contention costs: at 1000 simultaneous requests Hikari reached 10/10 active with up to 180 requests waiting
for a connection (acquire p95 0.33 s, max 1.8 s), Tomcat reached 200/200 busy threads and CPU 100 %. Client-side p95
was 1.6-2.1 s against 0.5-0.8 s measured inside Spring: the difference is queueing before the request reaches
the application. Correctness held regardless; latency is the price.

An earlier run of this scenario would have passed falsely: the TTL override silently did not bind (compose recreated
the backend with defaults), so the "new winner" was the previous winner reusing its still-live hold. The `ttlSeconds`
check caught it (that run exited 99); `lt.sh` now persists overrides and the scenario asserts the TTL. The expiry
results above are from the corrected run.

## 2. Throughput knee (mixed ~90 % browse / ~10 % hold→book→cancel, open arrival model)

Default configuration (Hikari 10, hold TTL 900 s, rate limit off), warm backend, two consecutive trials on the same
JVM. Achieved rate = iterations per second over a 40 s plateau; one iteration is about 1.3 HTTP requests.

| Target iterations/s | Achieved (trial 1 / 2) | p95 (trial 1 / 2) | p99 (trial 1 / 2) | Errors |
| --- | --- | --- | --- | --- |
| 800 | 797 / 797 | 7.1 / 9.3 ms | 59 / 72 ms | 0 % |
| 1000 | 1000 / 1001 | 12.3 / 7.6 ms | 68 / 34 ms | 0 % |
| 1200 | 1200 / 1200 | 31.6 / 22.0 ms | 87 / 75 ms | 0 % |
| 1400 | 1276 / 1279 (k6 dropped about 5 000 iterations) | 860 / 816 ms | 1.09 / 1.03 s | 0 % |

The knee sits between 1 200 and 1 400 iterations/s (about 1 500-1 800 requests/s) on 2 backend CPUs. Past it the
system queues instead of failing: zero HTTP errors at every level, but p95 jumps from tens of milliseconds to
about 0.8 s. At that plateau the backend sat at about 200 % CPU and PostgreSQL at about 205 % (each capped at 2 CPUs),
Hikari was 10/10 with up to 190 requests waiting, and Tomcat 200/200 busy. The k6 container peaked at about 120 % of its
300 % allowance, so the load generator was not the limit. Both the backend and PostgreSQL are at their CPU ceiling at
the same time, so this run does not say which one to scale first.

Run-to-run variance is large. The same 1000/s plateau gave p95 of 7.6-12.3 ms in the two runs above, but 98 ms (and
2 757 dropped iterations) in an earlier run that also used a leftover 10 s hold TTL. The cause was not isolated, so
treat single-run percentiles as indicative and quote ranges.

Hikari pool of 30 (one run after a restart, one warm run, never at steady state): the warm run gave p95 886 ms at
1000/s and 620 ms at 1200/s, against 8-12 ms and 22-32 ms with the default pool of 10. It looked worse, but latency
improved as load rose in both pool-30 runs, which means they were not steady, and GC and PostgreSQL load were not
captured. This is **not** evidence that a larger pool hurts; it is a Phase 2 experiment to repeat in reversed order.

## 3. Redis outage (`redis-chaos.js`, PHASE 75 s, 20 hold users + 10 reads/s)

Redis stopped at +75 s, restarted at +150 s, 247 s measured.

| Traffic | While Redis is down |
| --- | --- |
| Public reads (seat map, search; no token, no Redis) | **Unaffected**: 750/750 `200`, p95 11.6 ms (before: 10.9 ms) |
| Authenticated holds | 108 `200` during the phase; the other holds failed. Server side counted 2 385 `401` in the run (every read was `200`, so those are authenticated requests) |

The mechanism was reproduced separately: with Redis stopped, one request with a valid access token took **60.14 s**
and returned `401 {"message":"Token invalid"}`; an unauthenticated request in the same minute returned `200` in 16 ms.
Every authenticated request calls `redisTemplate.hasKey` for the logout blacklist; no timeout is configured, so
Lettuce's 60 s default applies, and the resulting Redis exception is not a `JwtException`, so it escapes the filter and
is answered by the entry point as a generic 401 (inferred from the default message; the stack was not captured). A
frontend would read that as "session expired" after a minute of waiting. The fast medians in the k6 summary come from
the public reads; authenticated requests are the slow ones.

What this run did **not** test: `holdSeats` was never reached during the outage because authentication fails first, so
whether a Redis failure inside the hold path starves the Hikari pool is unmeasured (the pool showed at most 7 waiting).
No invariant was violated, and after restart holds succeeded again within the run (6 066 `200` in the final phase).
The k6 status list in this script has no `401`, so the most common failure was not counted client-side; the numbers above
come from the server counters and the separate repro.

Two earlier attempts at this drill were discarded: the laptop slept mid-run (reported window 6 267 s), and another never
stopped Redis because the script bypassed `lt.sh`.

## 4. Rate limiting (`rate-limit.js`, limiter on)

100 wrong-password logins from one address: 5 × `401`, 95 × `429`, **0 × 5xx**.

## 5. Payment-expiry scheduler drain (`scripts/scheduler-drain.sh`)

600 unpaid PENDING bookings with deadlines moved past the 90 s grace period: the scheduler released exactly 50 per
minute (600 → 0 in 680 s). That caps cleanup at about 3 000 expired bookings per hour; a burst of abandoned
bookings holds its seats until the backlog drains.

A standalone funnel run (`funnel.js`, up to 200 users with think time, about 61 iterations/s, 49 501 requests, 0 %
errors, hold p95 14 ms, create-booking p95 30 ms) was executed with a leftover 10 s hold TTL, so it is not part of the
tables above.

## Observations about the code found while measuring (not changed)

- Unknown URLs (for example `/actuator/health` on the API port when Actuator moves) return **500**
  `INTERNAL_ERROR` with a stack trace in the log, because `GlobalExceptionHandler` catches `NoResourceFoundException`
  in its generic `Exception` handler. This also pollutes the error counters.
- Every authenticated request performs a user lookup in PostgreSQL (`CustomUserDetailsService`) and a Redis lookup
  (blacklist); both sit on the hot path.

## Not covered

payOS payment-link creation and webhooks (require the real provider or a stub); sustained soak tests; more than one
backend instance; PostgreSQL/Redis failover; a deployed (Render/Vercel) environment; browser-level end-to-end.

---

# Phase 2, items 1-3: Redis outage handling and client-error statuses

Same stack and method as above. "Before" is the Phase 1 code (commit `feat(loadtest): …`), "after" is the working tree
with the changes below. `scripts/redis-outage-probe.sh` sends one request of each kind at the same moment while Redis is
stopped (host gone) or paused (hung peer), so both rows are the same procedure.

## What changed

1. **Timeouts:** `spring.data.redis.timeout` and `connect-timeout` default to 1 s (were Lettuce's 60 s / ~10 s).
   Override with `SPRING_DATA_REDIS_TIMEOUT` / `SPRING_DATA_REDIS_CONNECT_TIMEOUT`.
2. **503 instead of 401/500 when Redis cannot be reached:** `JwtFilter` (blacklist check) and `GlobalExceptionHandler`
   answer `503 {errorCode: SERVICE_UNAVAILABLE}` with `Retry-After: 5`. Only Redis connection failures and command
   timeouts qualify (`RedisOutage`); any other exception still propagates. This is **fail-closed**: if you would rather
   let requests through without the logout blacklist while Redis is down, the one place to change is the `catch` in
   `JwtFilter.doFilterInternal`.
3. **Framework client errors keep their status:** unknown URL 404 (`NOT_FOUND`), wrong method 405
   (`METHOD_NOT_ALLOWED`), unsupported media type 415, malformed path variable 400 (`INVALID_INPUT`); previously all 500
   with a stack trace in the log.

## Outage probe, one request of each kind (seconds to the response)

| Request | Before, stop | Before, pause | After, stop | After, pause |
| --- | --- | --- | --- | --- |
| Authenticated GET | 401 `Token invalid`, 60.2 s | 401, 60.0 s | **503, 1.07 s** | **503, 1.02 s** |
| `hold-seats` | 401, 60.2 s | 401, 60.0 s | **503, 1.07 s** | **503, 1.02 s** |
| `/auth/login` | 500, 60.2 s | 500, 60.1 s | **503, 1.19 s** (limiter off) / 3.16 s (limiter on) | 1.12 s / 3.26 s |
| `/auth/refresh` | 500, 60.2 s | 500, 60.0 s | **503, 1.14 s** (limiter off) / 2.05 s (limiter on) | 1.03 s / 2.08 s |
| Unknown URL under a public path | 500, 0.05 s | 500, 0.03 s | **404, 0.03 s** | **404, 0.02 s** |
| Public seat map (no Redis) | 200 | 200 | 200 | 200 |

Login and refresh also pass through the rate limiter and the failed-login limiter. Both fail open, but each costs one
timeout first, so with the limiter on (the default configuration) login takes about three timeouts. The "limiter on"
figures are from the same stack restarted with `LT_RATE_LIMIT=true`.

## Chaos drill, Redis stopped for 75 s under load (20 hold users + 10 reads/s)

| | Before | After |
| --- | --- | --- |
| Authenticated holds during the outage | mostly 401 after about 60 s each; 108 `200` | **1 240 × `503`**, p99 1.04 s, max 1.05 s; 100 `200` (served before the connection was noticed as dead) |
| `401` / `500` in the outage phase | 401 present (2 385 server-side), 500 on login/refresh | **0 / 0** (enforced as thresholds) |
| Public reads during the outage | p95 11.6 ms, all `200` | p95 11.4 ms, all `200` |
| Hikari (peak over the whole run) | 10 active, at most 7 waiting | 10 active, at most 6 waiting; holds keep a connection while they wait out their 1 s timeout, but reads in the outage phase were not delayed (p99 23 ms) |
| Reverse-lease and invariant checks | 0 violations | 0 violations, 0 orphan leases |

**Recovery lag.** After Redis returned, holds kept failing for roughly 12-15 s under load (240 `503` in the first 15 s,
80 more after). Both before and after the change: the lag existed in Phase 1 too. With no load, one authenticated request
recovered 3 s after Redis came back (Lettuce logged the reconnect 2.7 s after the start). The likely cause of the longer
lag is the JVM's 10 s negative DNS cache for the stopped container's hostname, i.e. an artefact of `docker stop`; this is
a hypothesis, not verified. Capping Lettuce's reconnect delay is a separate knob and was not changed.

## Regression check (timeouts must not turn contention into 503s)

| | Result |
| --- | --- |
| Last-seat race 1000 × 10 | 10 winners, 9 990 clean `409`, 0 unexpected, **0 `503`**, invariants clean |
| Mixed 1000 / 1200 / 1400 iterations/s (warm, default config) | p95 5.8 / 19.5 / 867 ms, achieved 998 / 1198 / 1260 per s, **0 % errors** (Phase 1: 7.6-12.3 / 22-32 / 816-860 ms). Exit code 99 is the `dropped_iterations` threshold at the 1400 knee, as before. |

## Tests added

`RedisOutageTest`, `GlobalExceptionHandlerTest` (503, 404, 405, 415, 400, DB timeout not mistaken for Redis),
three `ActuatorSecurityTest` cases for the filter, and `RedisOutageIT` (11 tests, real application and real Redis behind
`FaultyTcpProxy`, which can drop the host or hang the peer without touching the shared container). The IT covers the
filter and the service layer separately because the filter already answers 503 at the blacklist check, before any
controller runs: `holdSeats` and `createBooking` called directly roll back completely (no booking, ticket, passenger or
orphan lease, seat unchanged, Hikari back to 0); 15 concurrent holds against a pool of 10 all fail in about 3 s with no
pool timeout; a connection cut while a command is in flight still gives 503; login and refresh give 503.
`AbstractIntegrationTest.redis` became `protected` for this.

## Contract changes callers may notice

New `errorCode` values `SERVICE_UNAVAILABLE`, `NOT_FOUND`, `METHOD_NOT_ALLOWED`, `UNSUPPORTED_MEDIA_TYPE`,
`CLIENT_ERROR`; 405, 415 and 400 (malformed path variable) instead of 500; `Retry-After: 5` on 503.

## Known gaps

- Frontend: a page reload during an outage shows a temporarily signed-out UI (refresh gets 503); the refresh cookie
  survives and the session returns when Redis does. No frontend change was made.
- Logout during an outage cannot blacklist the access token, so that token stays valid until it expires (up to 15 min).
- Not tested: Redis answering slowly but alive (a `SET NX` that lands while its reply times out could leave an orphan
  lease, which blocks an available seat until the key expires; `lt.sh invariants` now checks for orphans), and Redis
  replying `LOADING` after a restart with a large dataset.

---

# Phase 2, items 4-6: expiry scheduler, user lookup cache, read path and indexes

Every "before" number comes from the Phase 2 items 1-3 commit (`9a75eab`) kept as a tagged image
(`flightlt-backend:base-9a75eab`) and re-run in alternation with the new build on the same data and machine state
(ABAB), because run-to-run variance on this laptop is large. Latency runs use `pg_stat_statements.track = none`;
leaving it on (`track = all`) cost a large share of the capacity and made the old build look far worse than it is (it achieved 406-811 of a 1000/s target with tracking on, and 981-997 with it off).

## What changed

- **Item 4, expiry scheduler:** one run now works through the expired bookings in keyset-paged batches (`batch-size` 100)
  until none are left, `max-per-run` (500) is reached, or the 45 s time budget is used; each booking still has its own
  transaction (Booking then Payment lock order, payOS cancel after commit). Paging by position `(payment_deadline, id)`
  instead of "the first N" means a booking that keeps failing cannot starve the ones behind it. The time budget is checked
  per booking. `app.booking.expiry.*` / `BOOKING_EXPIRY_*` settings; cron cadence and the 90 s grace period are unchanged.
  The scheduler also sets a real PostgreSQL `lock_timeout` of 3 s per booking transaction (see "Findings").
- **Item 5, user lookup cache:** `JwtFilter` takes the user row from `AuthenticatedUserCache` (Caffeine, 30 s TTL,
  10 000 entries, hit/miss metrics `cache.gets{cache="auth.user"}`). The token, including the Redis logout blacklist, is
  validated first on every request; only the user lookup is cached. It is used by `JwtFilter` only (an ArchUnit test
  enforces it), so login never sees cached data. Each request gets its own detached `User` built from an immutable
  snapshot, without the password hash, on a miss as well as a hit. `AUTH_USER_CACHE_TTL_SECONDS=0` turns it off.
  No endpoint changes a user's role or deletes a user today; one that does must call `evict`.
- **Item 6a, indexes (V13):** an expression index on `passenger_documents (identity_type, lower(btrim(identity_number)))`,
  one on `tickets (passenger_id)`, and a partial index on `flight_seats (held_by_user) WHERE status = 'HELD'`. The
  duplicate-passenger check in `createBooking` was a sequential scan of `passenger_documents` (V5 had dropped the
  unique index on `identity_number`, and it could not have served `LOWER(TRIM(...))` anyway).
- **Item 6b, read path:** flight detail and seat map load flight, airline, aircraft (with its airline) and airports in one
  fetch-joined statement; seat map rows are read as a small DTO through a JPQL constructor expression instead of ~180
  `FlightSeat` entities; search also fetches the aircraft's airline.
  No response body changed: `FlightReadContractIT` compares the full JSON of search (by code, by city and date), flight
  detail and seat map with golden files, with ids and timestamps masked.

## Results

**Scheduler drain** (600 unpaid bookings past the grace period, `scripts/scheduler-drain.sh`): **680 s before, 93 s after**
(500 on the first run, the remaining 100 on the next cron tick). Before, it freed exactly 50 per minute.

**Duplicate-passenger check and hold count** (`EXPLAIN (ANALYZE, BUFFERS)`, 100 000 bookings, `loadtest/seed/explain-*.sql`):

| Statement | Before | After V13 |
| --- | --- | --- |
| duplicate passenger check at booking creation | Seq Scan of `passenger_documents`, 26.8 ms | index scan, **0.22 ms** |
| live holds of one user (hold limit) | reads all live holds, 4.5 ms | bitmap scan on `held_by_user`, **0.20 ms** |

In the mixed run (`pg_stat_statements` on, same load) the duplicate check was the single largest PostgreSQL cost: 79-82 s
of execution time at 4.2-6.2 ms per call before, about 10 s at 0.48 ms per call after.

**SQL statements per read** (`FlightReadQueryCountIT`, Hibernate statistics): seat map **4 -> 2**, flight detail **5 -> 1**,
search unchanged at 2 in the test data (it also stops loading each aircraft's airline lazily).

**Public read path only** (`reads.js`: seat map 45 %, search 40 %, flight detail 15 %; two rounds each, alternating):

| Build | 1500/s | 2500/s | 3500/s | 4500/s |
| --- | --- | --- | --- | --- |
| before | 1500, p95 4.5-12.9 ms | 1900, p95 1.0-1.1 s | 1860-1900, p95 1.1 s | 1880-1960, p95 1.0-1.1 s |
| after, DTO seat rows (shipped) | 1490-1499, p95 5.9-6.0 ms | **2496-2498, p95 23-46 ms** | 2463-2623, p95 0.8-0.9 s | 2577-2613, p95 0.8 s |
| after, Spring Data interface projection (rejected) | 1351-1387, p95 1.4-1.5 s | 1336-1375, p95 1.5 s | 1330-1391, p95 1.5 s | 1364-1433, p95 1.4-1.5 s |

The read path saturated at about 1 900 requests/s before and about 2 550 after (+35 %), with the backend at two cores in
all three. The first version of item 6b used an interface projection for the seat rows and was **slower than before**
(about 1 350 requests/s): Spring Data backs interface projections with a proxy per row. The constructor-expression DTO
removed that cost. This regression was invisible to the SQL statement counts and to PostgreSQL time; only the alternating
load comparison showed it.

**Mixed load** (about 90 % reads, 10 % hold/book/cancel; `pg_stat_statements` off; two rounds each, alternating):

| Target iterations/s | Before: achieved, p95 | After: achieved, p95 |
| --- | --- | --- |
| 1000 | 984-989, 39-106 ms | 996, 32 ms (one outlier: 634 achieved, 2.1 s, first plateau of a run) |
| 1200 | 1198-1200, 36-63 ms | 1196-1198, 6.5-275 ms |
| 1400 | 1347-1395, 294-693 ms | **1387-1400, 40-245 ms** |
| 1600 | 1156-1206, 0.95-1.0 s | **1542-1582, 0.48-0.69 s** |

The knee moves from about 1 400 to about 1 600 iterations/s (+10-15 %). PostgreSQL and the backend were both at about two
cores at the knee before; the largest PostgreSQL cost is gone, but the backend is still CPU bound, which is why the
gain is smaller than the statement-level numbers suggest.

**Authenticated reads** (`auth-read.js`, `GET /bookings/my` with a valid token; this path runs the JWT filter, the Redis
blacklist check and the user lookup; cache on versus `AUTH_USER_CACHE_TTL_SECONDS=0` on the same image, two trials each):

| Target/s | Cache on: achieved, p95 | Cache off: achieved, p95 |
| --- | --- | --- |
| 2500 | 2497-2500, 1.6-2.2 ms | 2484-2490, 4.7-5.1 ms |
| 3500 | 3490-3497, 1.8-3.7 ms | 3423-3491, 26-160 ms |
| 5000 | **4591-4788**, 237-299 ms | 3623-3808, 376-381 ms |

The saturation point of this endpoint rises from about 3 700 to about 4 700 requests/s (+25 %); the user lookup itself
is cheap in PostgreSQL (0.009 ms, 540 000 calls in a run), so the gain is the JDBC round trip and entity hydration in the
backend, which is what limits it. The lookup disappears from the statement list when the cache is on.

**Last-seat race after all changes** (1000 contenders x 10 seats): 10 winners, 9 990 clean `409`, 0 unexpected;
invariants, Redis lease owner check and the orphan-lease check all clean.

## Findings (not fixed here)

- **The `lock.timeout` query hint does nothing on PostgreSQL.** `BookingRepository.findByIdForUpdate` and
  `PaymentRepository.findByIdForUpdate` declare `jakarta.persistence.lock.timeout = 3000`, but Hibernate's PostgreSQL
  dialect only honours NOWAIT and SKIP LOCKED, so a row lock held elsewhere is waited for **indefinitely**. It surfaced
  as a hung integration test (a booking locked by another transaction stalled the scheduler). The scheduler now sets a
  real `lock_timeout` per transaction; the same fix is still needed for user cancellation and the payment flows.
- With two backend instances both would scan the expired set. That is safe (status is re-checked under the lock) but
  wasteful; `SELECT ... FOR UPDATE SKIP LOCKED` belongs with the multi-instance work.
- Up to 500 payOS cancel calls per minute can now be queued on Boot's default async executor (unbounded queue); this is
  why `max-per-run` exists.
- `pg_stat_statements` with `track = all` is not free on two CPUs: use it to profile, not for latency runs.
- `spring.jpa.open-in-view` is enabled, so public reads keep a pooled connection through JSON serialization. Turning it
  off is a separate experiment (lazy-loading risk) and was not tried.
- Not changed, for a product decision: caching the seat map (stale availability means more `409` on hold). Search and
  flight detail could be cached briefly, with eviction on admin flight writes.
