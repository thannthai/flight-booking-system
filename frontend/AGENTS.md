# Hướng dẫn frontend

Áp dụng hướng dẫn chung trong [AGENTS.md](../AGENTS.md).

- Vite tải `index.html` và `src/main.tsx`. React Router quản lý `/` và `/payment/:result`. Các bước checkout dùng query parameters và draft state hiện có trên `/`.
- Trình duyệt gọi API cố định qua `/api/v1` cùng origin. Vite dev proxy đọc upstream từ `BACKEND_API_URL`. nginx chuyển tiếp API ở production, đặt `no-cache` cho `index.html` và cache dài cho asset có hash. [Cấu hình mẫu](nginx.conf)
- Giữ access token trong bộ nhớ và refresh qua cookie HttpOnly do backend cấp. Giữ single-flight refresh, Web Locks giữa các tab, epoch fencing, dọn draft theo tài khoản và chặn tự gửi lại yêu cầu đặt vé khi chưa rõ kết quả.
- Chạy `pnpm test`, `pnpm typecheck`, `pnpm lint` và `pnpm build` tại thư mục này. Chạy `pnpm test:e2e` sau khi build với Chromium. Node/jsdom kiểm tra proxy qua loopback. Playwright chạy Vite Preview với API giả lập.
