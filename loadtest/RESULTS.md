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
