# Architecture Decision Records

Các ADR ghi lại bối cảnh, quyết định, hệ quả và nơi đối chiếu trong mã nguồn hoặc test. Xem [kiến trúc hệ thống](../02-system-architecture.md) và [các luồng chính](../05-critical-flows.md).

| # | Decision | Status |
| --- | --- | --- |
| [0001](0001-modular-monolith-with-enforced-boundaries.md) | Modular monolith with an enforced module graph | Accepted |
| [0002](0002-seat-holds-redis-lease-and-database-update.md) | Seat holds: fenced Redis lease plus a conditional database update | Accepted |
| [0003](0003-lock-order-and-no-locks-across-provider-calls.md) | Booking-then-payment lock order and no locks across provider calls | Accepted |
| [0004](0004-backend-owned-payment-deadline-and-webhook-confirmation.md) | Backend-owned payment deadline and webhook-only confirmation | Accepted |
| [0005](0005-refresh-cookie-via-same-origin-proxy.md) | Refresh cookie qua proxy cùng origin và luân chuyển dùng một lần | Accepted |
| [0006](0006-redis-rate-limiting.md) | Redis fixed-window rate limiting that fails open | Accepted |
| [0007](0007-frontend-proxy-forwards-visitor-address.md) | Proxy frontend chuyển địa chỉ khách qua shared secret | Superseded by 0008 |
| [0008](0008-nginx-forwards-client-address.md) | nginx chuyển địa chỉ máy khách cho rate limit | Accepted |
| [0009](0009-ticket-email-transactional-outbox.md) | Gửi vé điện tử qua transactional outbox at-least-once | Accepted |

Khi thay thế một quyết định, thêm ADR mới và cập nhật trạng thái của ADR cũ.
