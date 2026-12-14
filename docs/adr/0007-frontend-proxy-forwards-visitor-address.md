# 0007. Proxy frontend chuyển địa chỉ khách qua shared secret

**Status** Superseded by [0008](0008-nginx-forwards-client-address.md). Quyết định cũ bổ sung cho [0006](0006-redis-rate-limiting.md).

## Bối cảnh

Ở cấu hình Vercel trước đây, backend nhận kết nối từ proxy. Khi thử đọc địa chỉ qua `X-Forwarded-For` theo số hop, hai máy khách ở hai mạng vẫn dùng chung bộ đếm.

## Quyết định trước đây

Proxy frontend lấy địa chỉ từ header do Vercel đặt, ưu tiên `x-vercel-forwarded-for` rồi `x-real-ip`. Proxy xóa các giá trị `X-Client-IP` và `X-Proxy-Secret` do máy khách gửi, rồi tự đặt hai header này. Backend chỉ dùng `X-Client-IP` khi shared secret khớp và giá trị có định dạng địa chỉ hợp lệ. Nếu kiểm tra thất bại, backend thử cách đếm hop rồi dùng địa chỉ socket.

## Hệ quả

Cấu hình cũ cần cùng một shared secret ở proxy và backend. Hai phía phải giữ kín và luân chuyển secret vì người biết giá trị này có thể tự khai địa chỉ gửi lên. [`ClientIpResolver`](../../backend/src/main/java/com/thanh/backend/common/ratelimit/ClientIpResolver.java), `ClientIpResolverTest` và `RateLimitIT` ghi lại hành vi tương thích của backend.
