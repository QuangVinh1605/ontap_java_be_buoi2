# Bài làm CinemaBox – Database + Backend

Họ tên: Nguyễn Quang Vinh
Mã sinh viên: B24DTCN452
Lớp: CNTT1

## Pha 1 (không dùng AI)

Tự đánh dấu phần đã xong trước mốc 1 (chỉ để GV tham khảo, không thay cho kết quả chấm):

- [X] I1  - [X] I2  - [X] I3  - [X] Endpoint GET /api/rooms/{id}
- [X] F1  - [] F2  - [X] F3  - [] API khách hàng (tạo, xem, danh sách, validate, lỗi)

Ghi chú (nếu có):

## Pha 2 (được dùng AI)

### Cách bạn chống bán vượt số ghế khi nhiều người đặt cùng lúc

Em dùng kết hợp **khoá công bằng theo `showtimeId` (`ReentrantLock(true)` dạng 1024 bucket ở tầng `BookingService`, bọc bên ngoài transaction)** cùng **khoá bi quan mức dòng trong CSDL (`@Lock(LockModeType.PESSIMISTIC_WRITE)` – `SELECT ... FOR UPDATE` trong `ShowtimeRepository.findByIdForUpdate`)** và **ràng buộc `CHECK (available_seats >= 0)` ngay trong `schema.sql`**. Khoá lạc quan (`@Version`) không phù hợp vì nếu gọi `PaymentGateway.charge()` trước khi phát hiện xung đột sẽ dẫn tới trừ tiền khi hết ghế hoặc gọi thanh toán lặp lại khi retry, còn dùng đơn thuần `SELECT ... FOR UPDATE` khi hàng chục luồng chờ nhau 80 ms/request sẽ chiếm giữ toàn bộ connection pool (HikariCP mặc định 10 kết nối) và dễ chạm `LOCK_TIMEOUT`. Đặt `ReentrantLock(true)` bên ngoài `TransactionTemplate.execute(...)` giúp các request cùng suất chiếu xếp hàng FIFO công bằng mà không giữ kết nối DB trong lúc chờ, chỉ commit xong mới nhả khoá cho request kế tiếp, trong khi các suất chiếu khác nhau vẫn chạy song song. Giải pháp đã được kiểm chứng bằng bộ test đồng thời trên HTTP server thật (`BookingConcurrencyTest` qua `./gradlew clean test`), đảm bảo không bán vượt ghế, không từ chối nhầm `409` khi còn đủ ghế, và giữ đúng bất biến `số ghế ban đầu = available_seats + tổng quantity CONFIRMED`.

### Cách bạn hoàn tác khi thanh toán lỗi

Toàn bộ luồng đặt vé trong `BookingService.createBooking` chạy bên trong `TransactionTemplate.execute(...)` (mở transaction sau khi đã giữ khoá theo `showtimeId`). Sau khi kiểm tra đủ ghế và tính `totalAmount` (giảm 20% làm tròn xuống với hạng `GOLD` bằng phép chia nguyên `(baseAmount * 4L) / 5L`), service trừ `available_seats` và gọi `showtimeRepository.saveAndFlush(showtime)` rồi mới gọi `paymentGateway.charge(customerId, totalAmount)`. Khi cổng thanh toán từ chối và ném `PaymentFailedException` (một `RuntimeException`), `TransactionTemplate` tự động rollback toàn bộ giao dịch (hoàn tác cập nhật `available_seats` đã flush xuống H2) và không chèn bản ghi `Booking` nào vào bảng `bookings`; `GlobalExceptionHandler` bắt `PaymentFailedException` để trả về HTTP `402` (`PAYMENT_FAILED`) theo cấu trúc `ApiError`.

### Test bạn đã viết (tên lớp, tên test, mỗi test kiểm tra điều gì)

- **`vn.rikkei.cinemabox.BookingApiTest`** (8 test dùng `MockMvc`, `JdbcTemplate`, kiểm tra quy tắc nghiệp vụ, hoàn tác, huỷ vé và ràng buộc CSDL):
  - `datVeThanhCong_khachStandard_tra201VaTruGhe`: Kiểm tra đặt vé hợp lệ cho khách `STANDARD`, trả về `201`, đủ 8 trường JSON, `status = CONFIRMED`, có `paymentRef`, `available_seats` giảm đúng `quantity`.
  - `datVeThanhCong_khachGold_giam20PhanTramVaLamTronXuong`: Kiểm tra khách hạng `GOLD` được giảm 20% và làm tròn xuống tới đồng (`99_999 * 0.8 = 79_999`), đồng thời kiểm tra biên hạn mức đúng `1_000_000` (`250_000 * 5 * 0.8`) vẫn thanh toán thành công.
  - `datVeSaiDuLieuDauVao_tra400ValidationFailed`: Kiểm tra thiếu cả 3 trường (`{}`), `quantity = 0`, `quantity = 7`, và JSON sai kiểu đều trả `400 VALIDATION_FAILED` đúng định dạng `ApiError` (có `details` khi vi phạm Bean Validation).
  - `datVeKhachHoacSuatChieuKhongTonTai_tra404NotFound`: Kiểm tra `customerId` hoặc `showtimeId` không tồn tại trả `404 NOT_FOUND`.
  - `datVeKhongDuGhe_tra409NotEnoughSeatsVaKhongDoiDuLieu`: Kiểm tra đặt vượt số ghế còn lại trả `409 NOT_ENOUGH_SEATS`, `available_seats` và tổng số booking không thay đổi.
  - `thanhToanBiTuChoi_tra402VaHoanTacDuLieu`: Kiểm tra khi `totalAmount > 1_000_000` (`250_000 * 5 = 1_250_000`), `FakePaymentGateway` ném `PaymentFailedException`, API trả `402 PAYMENT_FAILED`, `available_seats` giữ nguyên và không có vé `CONFIRMED` nào được lưu.
  - `huyVeConfirmed_tra200TraGheVaChanHuyLanHai`: Kiểm tra `POST /api/bookings/{id}/cancel` với vé `CONFIRMED` trả `200`, `status = CANCELLED`, giữ `paymentRef`, cộng trả lại ghế; huỷ lần hai trả `409 INVALID_STATE` và không cộng thêm ghế; huỷ vé không tồn tại trả `404 NOT_FOUND`.
  - `rangBuocCsdl_khongChoPhepAvailableSeatsAm`: Thử chạy SQL `UPDATE showtimes SET available_seats = -1` qua `JdbcTemplate`, xác nhận H2 ném `DataIntegrityViolationException` nhờ ràng buộc `chk_showtimes_available_seats`.

- **`vn.rikkei.cinemabox.BookingConcurrencyTest`** (4 test đồng thời qua `RANDOM_PORT` + `TestRestTemplate` + `ExecutorService` + `CountDownLatch` trên H2 riêng `cinemabox_concurrency`):
  - `nhieuLuongDatCungLuc_khongBanVuotGheVaDatDuSoGheConLai`: 30 luồng đặt cùng lúc (`quantity = 1`) vào suất còn 10 ghế; kiểm tra đúng 10 request trả `201`, 20 request trả `409 NOT_ENOUGH_SEATS`, `available_seats = 0`, mọi vé `CONFIRMED` đều có `payment_ref` dạng `PAY-...`.
  - `nhieuLuongDatCungLuc_lanRequestThanhToanLoi_khiConDuGhe`: 10 luồng lỗi thanh toán (`qty = 5`, `totalAmount = 1_250_000`) chạy song song 10 luồng hợp lệ (`qty = 2`) trên suất 40 ghế; kiểm tra đúng 10 `201`, 10 `402 PAYMENT_FAILED`, `available_seats = 20`.
  - `nhieuLuongDatCungLuc_lanRequestThanhToanLoi_khiTranhChapGheSatNut`: 12 luồng lỗi thanh toán (`qty = 5`) chạy song song 10 luồng hợp lệ (`qty = 2`) trên suất chỉ còn 10 ghế; kiểm tra đủ 5 request hợp lệ (`qty = 2`) vẫn đặt thành công (`201`) hết toàn bộ 10 ghế mà không bị kẹt hay `409` oan do request lỗi thanh toán giữ ghế trước, còn lại đều là `402`/`409` hợp lệ và giữ nguyên bất biến tổng ghế.
  - `huyVeVaDatVeDongThoi_chanHuyTrungVaGiuDungTongGhe`: Chạy song song 2 luồng huỷ trùng trên cùng vé `b1`, 2 luồng huỷ trùng trên cùng vé `b2` và 4 luồng đặt vé mới trên cùng suất chiếu; kiểm tra mỗi vé chỉ huỷ thành công 1 lần (`200`), lần trùng bị chặn (`409 INVALID_STATE`), và tổng `available_seats + SUM(CONFIRMED.quantity)` bằng đúng số ghế ban đầu.

### Nhật ký dùng AI

| # | Bạn hỏi AI điều gì | AI gợi ý gì | Bạn giữ / sửa / bỏ, vì sao |
|---|---|---|---|
| 1 | Cách chống bán vượt ghế khi nhiều luồng đặt vé cùng lúc và có hàm thanh toán ngoài mất 80 ms? | AI phân tích 3 hướng: (a) `@Version` optimistic lock, (b) trừ ghế trước ở Tx1 rồi gọi thanh toán ngoài và hoàn trả ghế ở Tx2 nếu lỗi, (c) khoá tuần tự theo `showtimeId` bằng `ReentrantLock` bên ngoài `TransactionTemplate` kết hợp `PESSIMISTIC_WRITE`. | **Bỏ (a) và (b), chọn và tinh chỉnh (c)**: bỏ (a) vì có nguy cơ gọi `PaymentGateway.charge` trước khi biết xung đột hoặc làm hụt request hợp lệ; bỏ (b) vì khi suất còn 5 ghế, một request lỗi thanh toán (`qty=5`) giữ ghế tạm trong 80 ms sẽ làm request hợp lệ (`qty=3`) đến cùng lúc bị trả `409 NOT_ENOUGH_SEATS` oan. **Sửa (c)** thành mảng 1024 `ReentrantLock(true)` (striped fair lock) bên ngoài `TransactionTemplate` để không rò bộ nhớ với `showtimeId` bất kỳ, tránh chờ trên kết nối Hikari/H2 `LOCK_TIMEOUT`. **Kiểm chứng:** chạy test `nhieuLuongDatCungLuc_lanRequestThanhToanLoi_khiTranhChapGheSatNut` với 22 luồng song song trên Tomcat thật qua `./gradlew clean test`, cả 5/5 request hợp lệ (`qty=2`) đều nhận `201` và `available_seats = 0`. |
| 2 | Cách xử lý validation, tính giảm giá `GOLD` và hoàn tác khi `FakePaymentGateway` ném `PaymentFailedException`? | AI gợi ý dùng Bean Validation (`@NotNull`, `@Min(1)`, `@Max(6)`), tính giảm 20% bằng số nguyên `(baseAmount * 4L) / 5L`, trừ ghế trước bằng `saveAndFlush` trong `TransactionTemplate` để rollback thực sự khi ném `PaymentFailedException`, và ánh xạ ngoại lệ sang `ApiError` trong `GlobalExceptionHandler`. | **Giữ nguyên phần tính toán và rollback; sửa nhỏ ở DTO validation**: giữ `@NotNull` nhưng **bỏ** ràng buộc `@Positive` trên `customerId`/`showtimeId` để ID âm hoặc `0` đi xuống tầng service và trả `404 NOT_FOUND` đúng quy tắc nghiệp vụ thay vì `400`; thêm handler cho `HttpMessageNotReadableException` và `MethodArgumentTypeMismatchException` để không bị rơi xuống `500`. **Kiểm chứng:** `BookingApiTest` (`datVeThanhCong_khachGold_giam20PhanTramVaLamTronXuong`, `datVeSaiDuLieuDauVao_tra400ValidationFailed`, `thanhToanBiTuChoi_tra402VaHoanTacDuLieu`) đều chạy xanh. |
| 3 | Thiết kế phần nâng cao: huỷ vé đồng thời và ràng buộc CSDL không cho `available_seats` âm. | AI gợi ý dùng chung `executeInShowtimeTransaction(showtimeId, ...)` cho `cancelBooking` (khoá `Showtime` trước rồi mới khoá `Booking` bằng `PESSIMISTIC_WRITE`), giữ nguyên `paymentRef`, chuyển trạng thái sang `CANCELLED` và trả lại ghế; đồng thời thêm `CONSTRAINT chk_showtimes_available_seats CHECK (available_seats >= 0)` vào `schema.sql`. | **Giữ giải pháp và bổ sung bước tra `showtimeId` trước khi vào khoá**: tra `findShowtimeIdById` để lấy đúng bucket khoá của suất chiếu trước khi mở transaction, đảm bảo thứ tự khoá luôn là `Showtime -> Booking` giống `createBooking`, loại bỏ nguy cơ deadlock và chặn huỷ trùng 2 lần cùng lúc. **Kiểm chứng:** `huyVeConfirmed_tra200TraGheVaChanHuyLanHai`, `huyVeVaDatVeDongThoi_chanHuyTrungVaGiuDungTongGhe` và `rangBuocCsdl_khongChoPhepAvailableSeatsAm` đều pass. |
