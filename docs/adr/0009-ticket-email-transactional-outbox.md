# 0009. Gửi vé điện tử qua transactional outbox at-least-once

**Status** Accepted

## Quyết định

`payment → notification` là cạnh module mới. Payment gọi enqueue trong transaction đang giữ khóa Booking → Payment. Notification đọc dữ liệu cần thiết để dựng snapshot và ghi vào `notifications`. Worker chỉ đọc nội dung snapshot khi gửi. Email không dựa vào `PaymentSuccessEvent`, vì tiến trình có thể dừng ngay sau database commit.

Worker claim theo batch nhỏ qua `FOR UPDATE SKIP LOCKED`, commit lease rồi mới gọi SMTP. Số lượt claim đóng vai trò fencing token. Sau lỗi SMTP, worker thử lại với backoff luỹ thừa đến giới hạn cấu hình. Booking thiếu email liên hệ có dòng `FAILED` với mã `RECIPIENT_MISSING`. Worker tạm ngừng khi chưa có host SMTP hoặc địa chỉ gửi, còn outbox tiếp tục được ghi.

## Hệ quả

Nếu SMTP chấp nhận thư rồi worker chết trước khi đánh dấu `SENT`, lượt nhận sau có thể gửi thêm một bản. Message-ID ổn định theo ID của dòng giúp hệ thống nhận diện thư trùng khi có hỗ trợ. Đây là ngữ nghĩa at-least-once với số lượt thử hữu hạn. `SENT` ghi nhận SMTP chấp nhận thư. Lỗi email không sửa lại booking hay payment. Các metric `notification.sent`, `notification.retry` và `notification.failed` theo dõi kết quả xử lý worker mà không gắn địa chỉ người nhận.

Snapshot chứa tên hành khách và email liên hệ. Khi triển khai, áp dụng chính sách lưu giữ dữ liệu cá nhân cho bảng và chỉ cấp quyền đọc cho vai trò cần thiết. V14 không enqueue lại các vé đã cấp trước migration.
