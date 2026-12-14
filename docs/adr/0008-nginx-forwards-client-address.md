# 0008. nginx chuyển địa chỉ máy khách cho rate limit

**Status** Accepted. Thay thế [0007](0007-frontend-proxy-forwards-visitor-address.md).

## Bối cảnh

nginx phục vụ SPA và nhận kết nối trực tiếp từ trình duyệt. Spring Boot cần địa chỉ máy khách để tính rate limit theo từng địa chỉ.

## Quyết định

Trên các request `/api/v1`, nginx ghi đè `X-Forwarded-For` bằng `$remote_addr` và loại bỏ `X-Client-IP` cùng `X-Proxy-Secret`. Với một hop nginx nhận trực tiếp kết nối máy khách, đặt `RATE_LIMIT_TRUSTED_PROXY_HOPS=1` và bỏ `RATE_LIMIT_PROXY_SECRET` trong cấu hình triển khai backend. [`nginx.conf`](../../frontend/nginx.conf)

## Hệ quả

Chỉ cho phép nginx kết nối đến backend. Khi khách có thể truy cập thẳng Spring Boot, họ có thể tự đặt `X-Forwarded-For` mà backend đang tin cậy. Nếu có thêm proxy hoặc CDN trước nginx, phải cấu hình lại cách xác định địa chỉ tin cậy theo topology thực tế. Sau triển khai, kiểm tra hai máy khách ở hai mạng dùng các bộ đếm riêng. [Hướng dẫn triển khai](../../README.md#deployment-configuration)
