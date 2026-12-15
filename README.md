# Flight Booking System

![Java 21](https://img.shields.io/badge/Java-21-334155?style=flat-square&logo=openjdk&logoColor=white)
![Spring Boot 3.5](https://img.shields.io/badge/Spring_Boot-3.5-334155?style=flat-square&logo=springboot&logoColor=white)
![Vite](https://img.shields.io/badge/Vite-8-334155?style=flat-square&logo=vite&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-334155?style=flat-square&logo=postgresql&logoColor=white)
![Redis 7](https://img.shields.io/badge/Redis-7-334155?style=flat-square&logo=redis&logoColor=white)
![TypeScript](https://img.shields.io/badge/TypeScript-334155?style=flat-square&logo=typescript&logoColor=white)

**[Run the demo locally](#chạy-demo-local-bằng-docker-compose)** · [Technical Highlights](#technical-highlights) · [Documentation](#documentation)

A full-stack flight booking application for searching flights, selecting seats, managing passengers and completing checkout through payOS. Built with a Spring Boot backend and Vite + React frontend, it focuses on consistent reservations under concurrent requests and asynchronous payment confirmation.

**Try demo** uses one shared account with simulated payment and no money transfer. Ordinary registered accounts use live payOS checkout. See [Run and try the demo](docs/04-demo-experience.md) for setup and the visitor flow.

Flights marked `DEMO` are simulated inventory. Printed e-tickets are demo booking confirmations, not airline boarding passes.

## Features

- **Flight discovery:** domestic/international airport data, one-way and round-trip search, airline/fare/time filters and airport-local departure/arrival times, plus a route map that follows the selected airports.
- **Seat selection:** economy/business seat maps, auto-assignment and temporary holds after sign-in.
- **Passenger management:** adult/child/infant validation, guardian selection, saved passenger quickfill and optional baggage, meal and insurance add-ons.
- **Booking and payment:** backend-calculated totals, booking references, payOS QR/checkout links and status recovery after reload.
- **Personal bookings:** history, payment continuation, pending-booking cancellation and printable confirmed tickets.
- **Authentication:** registration, login, refresh and logout with account-bound checkout cleanup.
- **Administration APIs:** airport, airline, aircraft and flight management.

Khách nhận email vé điện tử sau khi thanh toán thành công nếu backend đã cấu hình SMTP. Xác nhận cũng hiển thị trong trang kết quả và My Bookings. Voucher application and refund execution remain planned workflows.

## Technical Highlights

- **Concurrency-safe allocation:** Redis leases and conditional seat updates protect competing reservations. Retries preserve hold deadlines; stale cleanup cannot release a newer hold. [Sequence](docs/05-critical-flows.md#1-seat-hold-and-booking-creation) · [Decision 0002](docs/adr/0002-seat-holds-redis-lease-and-database-update.md)
- **Transaction consistency:** booking records, legs, passengers, tickets and seat claims commit together. Provider network calls run outside payment preparation/attachment transactions, and rows are always locked booking-first. [Decision 0003](docs/adr/0003-lock-order-and-no-locks-across-provider-calls.md)
- **Idempotent payment confirmation:** verified receipts are checked against the payable amount and deadline; duplicate callbacks do not issue tickets again, and late receipts cannot reopen cancelled bookings. [Sequence](docs/05-critical-flows.md#2-payment-webhook) · [Decision 0004](docs/adr/0004-backend-owned-payment-deadline-and-webhook-confirmation.md)
- **Session lifecycle:** single-use refresh tokens and account-bound cleanup protect session recovery, logout and account switching. [Decision 0005](docs/adr/0005-refresh-cookie-via-same-origin-proxy.md)
- **Recovery after uncertain requests:** checkout avoids automatically resending a booking request whose previous outcome is unknown.

## Engineering Quality

- **Architecture as tests:** an ArchUnit test locks the module dependency graph and layer rules, so a new cross-module dependency fails the build. [Decision 0001](docs/adr/0001-modular-monolith-with-enforced-boundaries.md)
- **Proven against real services:** concurrency, rollback and webhook-idempotency scenarios run on PostgreSQL and Redis through Testcontainers rather than mocks.
- **Upgrade-safe migrations:** a database seeded with bookings, tickets and payments at an older schema is upgraded to the latest migration and checked.
- **CI quality gates:** coverage thresholds on the core booking and payment services, a gitleaks scan of the full git history, and a production dependency audit.
- **Fail-fast production configuration:** the production profile refuses to start without HTTPS origins and callbacks, Secure cookies and database credentials, and turns SQL logging and API docs off.

## Tech Stack

| Area | Technologies and purpose |
| --- | --- |
| Backend | Java 21, Spring Boot 3.5, Spring Security, Spring Data JPA and Bean Validation. |
| Frontend | Vite 8, React 19, React Router 7, TypeScript and Tailwind CSS. |
| Persistence | PostgreSQL with Flyway migrations for durable business records and schema evolution. |
| Temporary state | Redis 7 for seat leases and authentication-related state. |
| Payments | payOS SDK, QR checkout and verified webhooks; marked demo accounts use simulated checkout. |
| Maps | MapLibre GL JS and OpenFreeMap. |
| Testing | JUnit, Mockito, ArchUnit and PostgreSQL/Redis Testcontainers with a JaCoCo coverage gate; Node/jsdom regressions and Playwright browser smoke. |
| Tooling | Maven Wrapper, pnpm, Docker Compose, GitHub Actions and gitleaks. |

## Architecture

```mermaid
flowchart LR
    Browser["Browser"]
    Frontend["React SPA<br/>Vite dev server or nginx"]
    Backend["Spring Boot<br/>Modular monolith"]
    DB[(PostgreSQL)]
    Redis[(Redis)]
    PayOS["payOS"]
    OpenFreeMap["OpenFreeMap"]

    Browser <-->|Pages and API requests| Frontend
    Frontend <-->|REST /api/v1| Backend
    Backend <--> DB
    Backend <--> Redis
    Browser -->|Map style and tiles| OpenFreeMap
    Backend -->|Checkout link| PayOS
    PayOS -->|Webhook verified by backend| Backend
```

The backend modules share one application and database. The browser calls same-origin `/api/v1` through Vite in development or nginx in production. Spring Boot owns booking, pricing and authorization. The frontend polls persisted payment status, so a browser redirect alone never confirms payment.

## Run Locally

### Chạy demo local bằng Docker Compose

Cần Docker Compose và OpenSSL. Từ thư mục gốc của repo:

```sh
sh scripts/compose-env.sh
docker compose -f docker-compose.full.yml config --quiet
docker compose -f docker-compose.full.yml up -d --build
docker compose -f docker-compose.full.yml ps
```

Khi các service báo `healthy`, mở **http://localhost:3000** và chọn **Try demo**. Stack chạy PostgreSQL 17, Redis 7, Spring Boot và nginx phục vụ SPA. nginx là service duy nhất mở cổng trên máy chủ, tại `127.0.0.1:3000`. Đây là demo local qua HTTP, không có TLS, với `COOKIE_SECURE=false`. Tài khoản demo dùng thanh toán mô phỏng. Các khóa payOS trong stack chỉ là giá trị giả.

Script tạo JWT secret và mật khẩu ngẫu nhiên trong `.env.compose/`, thư mục đã được Git bỏ qua. Chạy lại script sẽ dùng lại các file hiện có để khớp mật khẩu của volume PostgreSQL. Compose nạp ba hãng bay mẫu sau Flyway. Backend dùng các hãng này để sinh lịch demo cho 30 ngày, với các chuyến sắp khởi hành được bỏ qua theo quy tắc hiện có.

Dọn container và xóa dữ liệu demo trong volume PostgreSQL:

```sh
docker compose -f docker-compose.full.yml down -v
```

### Xem email demo bằng Mailpit

Mở **http://127.0.0.1:8025** sau khi chạy Compose. Chọn **Try demo**, đặt vé bằng địa chỉ liên hệ giả như `traveler@example.invalid` rồi xác nhận thanh toán demo. Mailpit hiển thị email vé với PNR, hành trình, giờ bay theo múi giờ sân bay, hành khách, ghế và tổng tiền. Cùng quy trình này dùng được với [hai instance backend](#chạy-2-instance-backend). SMTP chỉ dùng trong mạng Compose. UI và API Mailpit chỉ mở trên loopback.

Có thể đọc hộp thư demo qua `curl http://127.0.0.1:8025/api/v1/messages`. Nếu Mailpit dừng, thanh toán demo vẫn hoàn tất và worker thử gửi lại theo lịch. `down -v` xóa cả hộp thư demo.

Ngoài Compose, cấu hình `SPRING_MAIL_HOST`, `SPRING_MAIL_PORT` và `NOTIFICATION_FROM` để bật gửi mail. Có thể đặt `NOTIFICATION_ENABLED=false` để tạm dừng worker. Khi thiếu host hoặc địa chỉ gửi, backend vẫn ghi outbox và chờ cấu hình. [ADR 0009](docs/adr/0009-ticket-email-transactional-outbox.md)

### Chạy 2 instance backend

Từ thư mục gốc của repo:

```sh
sh scripts/compose-env.sh
docker compose -f docker-compose.full.yml -f docker-compose.scale.yml up -d --build
docker compose -f docker-compose.full.yml -f docker-compose.scale.yml ps
```

Stack dùng project riêng `skyway-scale` và phục vụ **http://localhost:3000** qua HTTP local, không có TLS. Dừng stack một instance trước nếu đang dùng cổng 3000. Hai backend giữ nguyên giới hạn CPU/RAM của từng instance và dùng chung PostgreSQL, Redis và JWT secret. Chỉ nginx publish cổng lên loopback.

nginx chia request theo round-robin và cập nhật IP backend qua DNS nội bộ Docker. Khi peer chưa nhận POST do lỗi kết nối, nginx có thể thử peer còn lại. POST đã gửi upstream sẽ không được phát lại sang peer khác. [Cấu hình upstream](compose/scale/upstream.conf) · [Thiết lập retry](compose/scale/40-upstream.sh)

Chỉ thêm [`docker-compose.scale-test.yml`](docker-compose.scale-test.yml) khi cần `X-Upstream-Addr` và log upstream. Để chạy kịch bản tranh ghế trên DB throwaway, dùng override này với `SCALE_TEST_RATE_LIMIT_ENABLED=false`. Các bước kiểm tra rate limit dùng mặc định `true`. Không nạp fixture `loadtest/seed/seed.sql` lên DB đang sử dụng, vì script xóa dữ liệu trước khi seed.

Trong lần kiểm chứng local, 40 request chia đều 20/20. Refresh qua replica khác trả 200 và cookie cũ trả 401 khi dùng lại. Năm lần đăng nhập sai liên tiếp từ cùng nguồn làm lần thứ sáu trả 429, còn container thuộc nguồn khác có bộ đếm riêng. Năm vòng tranh ghế với 200 người dùng mỗi vòng đều có một lượt giữ thành công và 199 phản hồi 409. Scheduler hủy đúng một lần cả 300 booking quá hạn và nhả 300 ghế. Trong 106 GET khi dừng và thay một replica, không có HTTP 5xx và nginx nhận lại replica tại IP mới mà không cần restart.

Dọn stack demo gồm cả volume dữ liệu:

```sh
docker compose -f docker-compose.full.yml -f docker-compose.scale.yml down -v
```

### Chạy từng thành phần để phát triển

### Prerequisites

- JDK 21.
- Node.js 24 and pnpm 12.3.4, matching frontend CI.
- Docker with Docker Compose for PostgreSQL 17 and Redis 7.
- OpenSSL for the example local JWT-key command, and your payOS development integration credentials.

### 1. Start local services

```sh
git clone https://github.com/thannthai/flight-booking-system.git
cd flight-booking-system
docker compose up -d postgres redis
```

Wait for PostgreSQL and Redis to finish starting. The backend defaults match [docker-compose.yml](docker-compose.yml): PostgreSQL database `flight_booking` on port 5432 and Redis on port 6379. Use `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` and `SPRING_DATA_REDIS_*` to override them.

### 2. Start the backend

In a terminal at the repository root, replace the payOS placeholders with your development values:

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

The API runs at `http://localhost:8080`; Flyway applies migrations at startup. Spring Boot reads exported variables and does not automatically load `backend/.env`. Keep credentials out of Git. Payment confirmation requires a configured, publicly reachable webhook.

### 3. Start the frontend

In another terminal at the repository root:

```sh
npm install --global pnpm@12.3.4
cd frontend
pnpm install --frozen-lockfile
test -f .env.local || cp environment.example .env.local
pnpm dev
```

Open **http://localhost:3000**. Vite reads the server-only `BACKEND_API_URL` from the environment or `frontend/.env.local`, with `http://localhost:8080/api/v1` as the default. The browser uses `/api/v1` on the frontend origin, including for the refresh cookie.

A fresh database includes airports but no flight schedules. Add inventory through
admin APIs or configure the [optional demo generator](docs/02-system-architecture.md#54-events-listeners-and-jobs) before searching.

## Deployment configuration

Chạy `pnpm build` trong `frontend/` rồi phục vụ nội dung `dist/` bằng nginx. Đặt [cấu hình mẫu](frontend/nginx.conf) trong khối `http`, trỏ `root` đến thư mục đã chép file và đặt `proxy_pass` đến địa chỉ nội bộ của backend. Khi nginx và service `backend` chạy cùng mạng Docker Compose, dùng `proxy_pass http://backend:8080;`. Giữ nguyên đường dẫn `/api/v1` bằng cách để URL upstream không có hậu tố URI.

Mẫu lắng nghe cổng 3000 và phục vụ `index.html` cho các URL như `/payment/success` và `/payment/cancel`. nginx bật gzip cho HTML, văn bản, JavaScript, CSS và JSON. File có hash trong `/assets/` được cache một năm với `immutable`. `index.html` dùng `no-cache` để trình duyệt kiểm tra lại khi triển khai bản mới.

Ở production, cấu hình hostname công khai, TLS, CORS và payOS return/cancel URLs tương ứng trên HTTPS. Đặt `COOKIE_SECURE=true`. Khi nginx trực tiếp nhận kết nối từ máy khách và là proxy duy nhất, đặt `RATE_LIMIT_TRUSTED_PROXY_HOPS=1`, bỏ `RATE_LIMIT_PROXY_SECRET` và chỉ cho nginx kết nối đến backend. Nếu có proxy khác trước nginx, cấu hình địa chỉ máy khách theo topology thực tế. [Hướng dẫn triển khai](docs/02-system-architecture.md#55-deployment-configuration-boundary) · [ADR 0008](docs/adr/0008-nginx-forwards-client-address.md)

Kiểm tra cú pháp mẫu từ `frontend/`:

```sh
docker run --rm -v "$PWD/nginx.conf:/etc/nginx/conf.d/default.conf:ro" nginx:1.27-alpine nginx -t
```

## API Documentation

After starting the backend:

- [Swagger UI](http://localhost:8080/swagger-ui.html)
- [OpenAPI JSON](http://localhost:8080/v3/api-docs)

These are local development endpoints. Protected APIs require a Bearer access token; administrative APIs require `ROLE_ADMIN`.

## Testing

From `backend/`, with Docker available for integration tests:

```sh
./mvnw clean verify
```

From `frontend/`:

```sh
pnpm test
```

See [verification commands](AGENTS.md#commands-and-verification) for type checking,
lint, dependency audit, production build and Playwright. Integration tests use
isolated services; browser tests mock APIs.

## Documentation

- [Project Specification](docs/01-project-specification.md) — features, scope and key business rules.
- [System Architecture](docs/02-system-architecture.md) — module boundaries, integrations and design decisions.
- [Database Design](docs/03-database-design.md) — tables, relationships and integrity protections.
- [Run and Try the Demo](docs/04-demo-experience.md) — backend setup and the shared-account visitor flow.
- [Critical Flows](docs/05-critical-flows.md) — seat hold and booking, payment webhook, and booking expiry sequences.
- [Architecture Decisions](docs/adr/README.md) — short records of the main design choices and their trade-offs.
