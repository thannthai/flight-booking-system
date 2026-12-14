# 0005. Refresh cookie qua proxy cùng origin và luân chuyển dùng một lần

**Status** Accepted

## Bối cảnh

Frontend và backend được triển khai riêng. Trình duyệt cần khôi phục phiên bằng refresh cookie và backend cần xử lý đúng khi hai yêu cầu gửi cùng một token.

## Quyết định

Access token chỉ nằm trong bộ nhớ của tab và được gửi qua Bearer header. Backend đặt refresh cookie với `HttpOnly`, `Path=/api/v1/auth`, `SameSite=Lax` và `Secure` ở production. Trình duyệt gọi `/api/v1` trên cùng origin. Vite dev proxy chuyển tiếp khi phát triển và nginx chuyển tiếp khi triển khai SPA. Cả hai giữ nguyên đường dẫn API và `Set-Cookie` của backend.

Backend dùng một lệnh Redis `DELETE` có kiểm tra kết quả để thu hồi refresh token cũ. Yêu cầu xóa thành công nhận bộ token mới. Frontend dùng single-flight trong mỗi tab, Web Locks để tuần tự hóa refresh, login và logout giữa các tab, và epoch để loại response của phiên cũ.

## Hệ quả

Các tab vẫn có thể tranh cùng cookie trên trình duyệt thiếu Web Locks. Backend tiếp tục đảm bảo mỗi refresh token chỉ được dùng một lần. Cần kiểm tra login, reload, refresh và logout trên domain HTTPS đã triển khai để xác nhận thiết lập cookie của môi trường đó.

## Đối chiếu

[`vite.config.mjs`](../../frontend/vite.config.mjs), [`nginx.conf`](../../frontend/nginx.conf), [`auth-session.ts`](../../frontend/lib/auth-session.ts), [`CookieUtils`](../../backend/src/main/java/com/thanh/backend/common/utils/CookieUtils.java), [`JwtService`](../../backend/src/main/java/com/thanh/backend/auth/service/JwtService.java), `RefreshRotationIT`, `ProductionEnvironmentTest` và [test Web Locks giữa hai tab](../../frontend/e2e/auth-tabs.spec.ts).
