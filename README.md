# Flight Booking System

Flight reservation with concurrent seat holds and asynchronous payment confirmation.

[![Backend CI](https://github.com/thannthai/flight-booking-system/actions/workflows/ci.yml/badge.svg)](https://github.com/thannthai/flight-booking-system/actions/workflows/ci.yml)
[![Frontend CI](https://github.com/thannthai/flight-booking-system/actions/workflows/frontend-ci.yml/badge.svg)](https://github.com/thannthai/flight-booking-system/actions/workflows/frontend-ci.yml)
[![Secret Scan](https://github.com/thannthai/flight-booking-system/actions/workflows/secret-scan.yml/badge.svg)](https://github.com/thannthai/flight-booking-system/actions/workflows/secret-scan.yml)

![Java 21](https://img.shields.io/badge/Java-21-334155?style=flat-square&logo=openjdk&logoColor=white)
![Spring Boot 3.5](https://img.shields.io/badge/Spring_Boot-3.5-334155?style=flat-square&logo=springboot&logoColor=white)
![React 19](https://img.shields.io/badge/React-19-334155?style=flat-square&logo=react&logoColor=white)
![PostgreSQL 17](https://img.shields.io/badge/PostgreSQL-17-334155?style=flat-square&logo=postgresql&logoColor=white)
![Redis 7](https://img.shields.io/badge/Redis-7-334155?style=flat-square&logo=redis&logoColor=white)

[Run Locally](#run-locally) · [Architecture](#architecture) · [Database Design](#database-design) · [Testing & CI](#testing--ci)

A flight reservation system built with Spring Boot and React. Travelers can search flights, hold seats, pay through payOS, and receive an e-ticket by email. The backend coordinates competing seat holds, verifies payment webhooks, and queues ticket email in the same transaction that confirms payment.

## Features

| Area | What you can do |
| --- | --- |
| Search | Find one-way or round-trip flights, filter by airline, fare or time, and view schedules in each airport's local time. |
| Seats and passengers | Choose seats or use automatic assignment, add adult, child and infant travelers, and select baggage, meals and insurance. |
| Checkout | Pay by QR code or checkout link. The app retrieves payment status after a page reload. |
| My Bookings | View booking history, resume payment, cancel pending bookings, and print confirmed tickets. When SMTP is configured, the booking contact receives an email confirmation. |
| Administration | Manage airports, airlines, aircraft and flights through protected APIs. |

| Flight search | Seat selection |
| --- | --- |
| ![Search results for a simulated flight from Ho Chi Minh City to Hanoi](docs/assets/flight-search-results.png) | ![Economy seat map and the assigned seat for the demo passenger](docs/assets/seat-selection.png) |

| QR payment | Confirmed e-ticket |
| --- | --- |
| ![Simulated checkout showing the demo QR code, amount and payment confirmation button](docs/assets/demo-qr-payment.png) | ![Issued demo e-ticket showing the booking reference, itinerary and seat](docs/assets/confirmed-e-ticket.png) |

## Architecture

```mermaid
flowchart LR
    Browser["Browser"]
    Nginx["nginx<br/>React SPA and API proxy"]
    subgraph Backend["Spring Boot · Modular monolith"]
        B1["Instance #1"]
        B2["Instance #2 · optional"]
    end
    Postgres[(PostgreSQL)]
    Redis[(Redis)]
    PayOS["payOS"]
    SMTP["SMTP<br/>Mailpit in local Compose"]

    Browser -->|SPA and same-origin API requests| Nginx
    Nginx -->|REST /api/v1| B1
    Nginx -.->|Scale override| B2
    Backend -->|Business records and email outbox| Postgres
    Backend --> Redis
    Backend -->|Create checkout link| PayOS
    PayOS -->|Webhook on public deployment| Nginx
    Backend -->|Send ticket email| SMTP
    style B2 stroke-dasharray: 5 4
```

The default Compose stack runs one Spring Boot instance. With [the scale override](docker-compose.scale.yml), nginx distributes API requests in round-robin across two replicas that share PostgreSQL and Redis. In development, Vite serves the SPA and proxies `/api/v1` on the same origin.

Redis stores seat leases, refresh-token records, the logout blacklist and rate-limit counters.

Each Spring Boot instance runs the same modular monolith with `auth`, catalog (`airport`, `airline`, `aircraft`), `flight`, `booking`, `payment` and `notification` modules, plus shared `common` infrastructure. [ArchitectureTest](backend/src/test/java/com/thanh/backend/ArchitectureTest.java) uses ArchUnit to enforce allowed module dependencies and layer rules. See [System Architecture](docs/02-system-architecture.md) for the module graph and deployment details.

## Database Design

The diagram shows the core tables with selected columns, PostgreSQL types and key markers. Each ticket identifies a passenger on one leg and can reference a seat. Lap infants have a ticket with no assigned seat.

```mermaid
erDiagram
    direction TB
    airlines {
        bigint id PK
        varchar code UK
        varchar name
    }
    aircrafts {
        bigint id PK
        bigint airline_code_id FK
        varchar registration_no UK
        varchar model
        integer business_seats
        integer economy_seats
    }
    airports {
        bigint id PK
        varchar iata_code UK
        varchar name
        varchar timezone
    }
    flights {
        bigint id PK
        bigint airline_code_id FK
        bigint aircraft_id FK
        bigint origin_iata_id FK
        bigint dest_iata_id FK
        varchar flight_no
        timestamptz departure_time
        timestamptz arrival_time
        varchar status
        numeric base_price
    }
    flight_seats {
        bigint id PK
        bigint flight_id FK
        varchar seat_no
        varchar cabin_class
        varchar status
        numeric price
        bigint held_by_user FK "nullable"
        timestamptz held_until "nullable"
    }
    users {
        bigint id PK
        varchar email UK
        varchar role
        varchar demo_alias UK "nullable"
    }
    booking {
        bigint id PK
        bigint user_id FK
        bigint cancelled_by FK "nullable"
        varchar pnr UK
        varchar trip_type
        varchar status
        numeric total_amount
        timestamptz payment_deadline
    }
    booking_legs {
        bigint id PK
        bigint booking_id FK
        bigint flight_id FK
        integer leg_order
        varchar direction
    }
    passengers {
        bigint id PK
        bigint user_id FK "nullable"
        bigint guardian_id FK "nullable"
        varchar full_name
        date date_of_birth
    }
    passenger_documents {
        bigint id PK
        bigint passenger_id FK
        varchar identity_type
        varchar identity_number
        date identity_expiry
    }
    tickets {
        bigint id PK
        bigint booking_id FK
        bigint booking_leg_id FK
        bigint passenger_id FK
        bigint flight_seat_id FK "nullable"
        varchar ticket_no
        varchar passenger_type
        varchar status
        numeric price
    }
    add_on_services {
        bigint id PK
        bigint ticket_id FK
        varchar service_type
        numeric price
        integer quantity
    }
    payments {
        bigint id PK
        bigint booking_id FK
        bigint order_code UK
        varchar provider_txn_id UK
        varchar provider
        varchar status
        numeric amount
        timestamptz paid_at
    }
    notifications {
        bigint id PK
        bigint booking_id FK
        bigint user_id FK
        varchar type
        varchar status
        integer attempts
        timestamptz next_attempt_at
        timestamptz locked_until
        timestamptz sent_at
    }

    airlines ||..o{ aircrafts : owns
    airlines ||..o{ flights : operates
    aircrafts ||..o{ flights : assigned_to
    airports ||..o{ flights : origin
    airports ||..o{ flights : destination
    flights ||..o{ flight_seats : offers
    users |o..o{ flight_seats : holds
    users ||..o{ booking : places
    users |o..o{ booking : cancels
    booking ||..o{ booking_legs : contains
    flights ||..o{ booking_legs : schedules
    booking ||..o{ tickets : owns
    booking_legs ||..o{ tickets : covers
    users |o..o{ passengers : saves
    passengers |o..o{ passengers : guards
    passengers ||..o{ passenger_documents : identifies
    passengers ||..o{ tickets : travels_on
    flight_seats |o..o{ tickets : assigned_to
    tickets ||..o{ add_on_services : includes
    booking ||..o{ payments : tracks
    booking ||..o{ notifications : queues
    users ||..o{ notifications : linked_to
```

- Seat labels are unique within a flight. Cancelled tickets can retain historical seat references after a seat becomes available again.
- A booking can retain multiple payment attempts. A partial unique index permits at most one `PENDING` payment per booking.
- A partial unique index permits at most one `TICKET_ISSUED` outbox entry per booking.

See the [full database design](docs/03-database-design.md), [column-by-column data dictionary](docs/03a-data-dictionary.md) and [Flyway migrations](backend/src/main/resources/db/migration/).

## Technical Highlights

- **Concurrent seat holds.** Redis grants one expiring lease per seat. A conditional PostgreSQL update decides who owns the hold. Release compares the lease token before deleting it, so a stale request cannot remove a newer lease. [Seat hold decision](docs/adr/0002-seat-holds-redis-lease-and-database-update.md)
- **Idempotent payment confirmation.** The backend checks the payment amount and deadline before completing the booking. Duplicate webhooks cannot issue tickets again, and a late payment cannot reopen a cancelled booking. Payment code locks the booking before the payment and keeps provider calls outside those transactions. [Payment webhook](docs/05-critical-flows.md#2-payment-webhook) · [Lock ordering](docs/adr/0003-lock-order-and-no-locks-across-provider-calls.md)
- **Transactional email outbox.** Payment confirmation and the email record commit together. Workers claim rows with `FOR UPDATE SKIP LOCKED`, then send via SMTP outside the transaction. Leases and backoff support retry after failures. Delivery is at least once. [Outbox decision](docs/adr/0009-ticket-email-transactional-outbox.md)
- **Session and checkout recovery.** Access tokens stay in memory and refresh uses a same-origin HttpOnly cookie. Refresh is coordinated across tabs, checkout drafts are account-bound, and booking requests with unknown outcomes are never automatically replayed. [Refresh cookie decision](docs/adr/0005-refresh-cookie-via-same-origin-proxy.md)

### Measured Results

These k6 results are from one Apple silicon laptop with Docker Desktop, a single backend capped at 2 CPUs and 1 GB, and the rate limiter off for these runs. They describe the local test environment. Production capacity and real payOS traffic were outside the measurement. [Recorded results and methodology](loadtest/RESULTS.md)

| Scenario | Observation |
| --- | --- |
| Last seat | With 1,000 distinct users competing for one seat in each of 10 rounds, each round produced one winner. The full run produced 9,990 HTTP `409` responses and zero invariant violations. |
| Redis outage | Authenticated GET and seat-hold probes went from HTTP `401` after about 60 s to HTTP `503` in about 1 s. |
| Expiry scheduler | Draining 600 unpaid bookings past the grace period took 680 s before the batching change and 93 s afterward. |
| Mixed workload | The throughput knee moved from about 1,400 to about 1,600 iterations/s with roughly 90% reads and 10% hold/book/cancel. |

## Run Locally

You need Docker with Docker Compose and OpenSSL. From the repository root:

```sh
sh scripts/compose-env.sh
docker compose -f docker-compose.full.yml up -d --build
docker compose -f docker-compose.full.yml ps
```

Open [the app](http://localhost:3000) once the services are healthy. Select **Try demo** in the app to use the seeded flights and simulated checkout. Use fictional passenger details and an address such as `traveler@example.invalid`. After payment, open [Mailpit](http://127.0.0.1:8025) to see the ticket email.

Only the app and the Mailpit UI/API publish host ports, both on loopback. The local setup uses HTTP with `COOKIE_SECURE=false`. The script generates local credentials under the Git-ignored `.env.compose/` directory and reuses them on subsequent runs.

To stop the stack and remove its data volumes:

```sh
docker compose -f docker-compose.full.yml down -v
```

### Run Two Backend Replicas

Stop the single-replica stack first to free ports `3000` and `8025`. Use `down` without `-v` to preserve its volumes. After generating the local credentials as above:

```sh
docker compose -f docker-compose.full.yml -f docker-compose.scale.yml up -d --build
docker compose -f docker-compose.full.yml -f docker-compose.scale.yml ps
```

The override starts a separate Compose project. nginx balances requests across both replicas and follows changes to their IP addresses through Docker DNS. It can retry a POST after a connection failure before sending the request upstream. Once nginx sends a POST to a backend, it will not replay it to the other replica. [Scale configuration](compose/scale/upstream.conf) · [Proxy retry configuration](compose/scale/40-upstream.sh)

To stop this project, run `docker compose -f docker-compose.full.yml -f docker-compose.scale.yml down`. Add `-v` to remove its data volumes.

### Develop Without the Full Stack

Use JDK 21, Node.js 24, pnpm 12.3.4, Docker Compose and OpenSSL. Start the backing services from the repository root:

```sh
docker compose up -d postgres redis
```

In a backend terminal, use fake `PAYOS_*` credentials for simulated payments with a configured demo account. Supply real payOS integration credentials only to exercise real checkout. See [demo backend setup](docs/04-demo-experience.md#run-the-demo) for the demo profile, database allowlist and account configuration.

```sh
cd backend
export JWT_SECRET="$(openssl rand -base64 32)"
export PAYOS_CLIENT_ID='your-development-client-id'
export PAYOS_API_KEY='your-development-api-key'
export PAYOS_CHECKSUM_KEY='your-development-checksum-key'
export PAYOS_RETURN_URL='http://localhost:3000/payment/success'
export PAYOS_CANCEL_URL='http://localhost:3000/payment/cancel'
./mvnw spring-boot:run
```

In another terminal, from the repository root:

```sh
cd frontend
pnpm install --frozen-lockfile
pnpm dev
```

The frontend is at `http://localhost:3000` and Vite proxies `/api/v1` to `http://localhost:8080/api/v1`. Override the target with `BACKEND_API_URL` in the environment or `frontend/.env.local`. Flyway runs at backend startup. A fresh database needs flight inventory from the administration API or the [demo flight generator](docs/02-system-architecture.md#54-events-listeners-and-jobs). Real payOS confirmation requires a publicly reachable webhook. The [local checkout walkthrough](docs/04-demo-experience.md) explains simulated checkout and email setup.

For local API exploration, use [Swagger UI](http://localhost:8080/swagger-ui.html) or the [OpenAPI document](http://localhost:8080/v3/api-docs) on the development backend.

## Tech Stack

| Layer | Tools |
| --- | --- |
| Backend | Java 21, Spring Boot 3.5, Spring Security, Spring Data JPA, Maven |
| Frontend | React 19, Vite 8, React Router 7, TypeScript, Tailwind CSS |
| Data | PostgreSQL 17, Flyway, Redis 7, Caffeine for authenticated user lookups |
| Integrations | payOS for payments, SMTP for ticket emails, Mailpit for local delivery |
| Runtime | nginx, Docker Compose |
| Testing & observability | Testcontainers, ArchUnit, JaCoCo, Playwright and k6. Micrometer metrics with Prometheus and Grafana in the [load-test stack](loadtest/docker-compose.yml). |

## Testing & CI

| Check | Command |
| --- | --- |
| Backend unit, integration, architecture and coverage checks | `cd backend && ./mvnw clean verify` |
| Frontend regression tests | `cd frontend && pnpm test` |
| Browser smoke tests with mocked APIs | `cd frontend && pnpm test:e2e` |

Backend integration tests use PostgreSQL and Redis through Testcontainers. The ticket email tests also use Mailpit. ArchUnit checks module dependencies, and JaCoCo enforces coverage thresholds. The frontend CI workflow runs regression tests, type checking, lint, a production dependency audit and a Vite build. A separate GitHub Actions workflow scans Git history with Gitleaks. See the [verification commands](AGENTS.md#commands-and-verification) for prerequisites and the full list of checks.

## Deployment

Run this version locally with [Docker Compose](#run-locally). There is no hosted deployment. See the [nginx example](frontend/nginx.conf) and [deployment configuration](docs/02-system-architecture.md#55-deployment-configuration-boundary) for self-hosting.

## Documentation

| Document | Contents |
| --- | --- |
| [Project Specification](docs/01-project-specification.md) | Features, scope and business rules |
| [System Architecture](docs/02-system-architecture.md) | Module boundaries, integrations and deployment |
| [Database Design](docs/03-database-design.md) | ERDs, schema and integrity constraints |
| [Data Dictionary](docs/03a-data-dictionary.md) | Column meanings, defaults, constraints and indexes |
| [Local Checkout Walkthrough](docs/04-demo-experience.md) | Simulated payment and ticket email |
| [Critical Flows](docs/05-critical-flows.md) | Seat holds, payment, ticket email and booking expiry |
| [Architecture Decisions](docs/adr/README.md) | Decisions and trade-offs |
| [Measured Results](loadtest/RESULTS.md) | Local concurrency, throughput, outage and expiry measurements |
