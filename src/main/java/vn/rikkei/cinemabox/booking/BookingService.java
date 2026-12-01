package vn.rikkei.cinemabox.booking;

import java.util.concurrent.locks.ReentrantLock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import vn.rikkei.cinemabox.common.ResourceNotFoundException;
import vn.rikkei.cinemabox.customer.Customer;
import vn.rikkei.cinemabox.customer.CustomerRepository;
import vn.rikkei.cinemabox.payment.PaymentGateway;
import vn.rikkei.cinemabox.showtime.Showtime;
import vn.rikkei.cinemabox.showtime.ShowtimeRepository;

/**
 * Xử lý nghiệp vụ đặt vé và huỷ vé với khoá theo suất chiếu kết hợp transaction + PESSIMISTIC_WRITE
 * để chống bán vượt ghế và tự động hoàn tác khi thanh toán thất bại.
 */
@Service
public class BookingService {

    private static final String STATUS_CONFIRMED = "CONFIRMED";
    private static final String STATUS_CANCELLED = "CANCELLED";
    private static final String LEVEL_GOLD = "GOLD";
    private static final int LOCK_STRIPES = 1024;

    private final ReentrantLock[] showtimeLocks;
    private final BookingRepository bookingRepository;
    private final ShowtimeRepository showtimeRepository;
    private final CustomerRepository customerRepository;
    private final PaymentGateway paymentGateway;
    private final TransactionTemplate transactionTemplate;

    public BookingService(
            BookingRepository bookingRepository,
            ShowtimeRepository showtimeRepository,
            CustomerRepository customerRepository,
            PaymentGateway paymentGateway,
            PlatformTransactionManager transactionManager) {
        this.showtimeLocks = new ReentrantLock[LOCK_STRIPES];
        for (int i = 0; i < LOCK_STRIPES; i++) {
            this.showtimeLocks[i] = new ReentrantLock(true);
        }
        this.bookingRepository = bookingRepository;
        this.showtimeRepository = showtimeRepository;
        this.customerRepository = customerRepository;
        this.paymentGateway = paymentGateway;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public BookingResponse createBooking(BookingRequest request) {
        return executeInShowtimeTransaction(request.showtimeId(), status -> {
            Customer customer = customerRepository.findById(request.customerId())
                    .orElseThrow(() -> new ResourceNotFoundException(
                            "Không tìm thấy khách hàng id=" + request.customerId()));

            Showtime showtime = showtimeRepository.findByIdForUpdate(request.showtimeId())
                    .orElseThrow(() -> new ResourceNotFoundException(
                            "Không tìm thấy suất chiếu id=" + request.showtimeId()));

            int quantity = request.quantity();
            if (showtime.getAvailableSeats() < quantity) {
                throw new NotEnoughSeatsException(
                        "Suất chiếu id=" + showtime.getId() + " không đủ ghế (còn " + showtime.getAvailableSeats() + ")");
            }

            long totalAmount = calculateTotalAmount(showtime.getPrice(), quantity, customer.getMemberLevel());

            // Trừ ghế trong DB trước khi gọi cổng thanh toán; nếu thanh toán ném PaymentFailedException,
            // transaction sẽ rollback thao tác này để giữ nguyên số ghế.
            showtime.setAvailableSeats(showtime.getAvailableSeats() - quantity);
            showtimeRepository.saveAndFlush(showtime);

            String paymentRef = paymentGateway.charge(customer.getId(), totalAmount);

            Booking booking = new Booking();
            booking.setCustomer(customer);
            booking.setShowtime(showtime);
            booking.setQuantity(quantity);
            booking.setTotalAmount(totalAmount);
            booking.setStatus(STATUS_CONFIRMED);
            booking.setPaymentRef(paymentRef);

            Booking saved = bookingRepository.saveAndFlush(booking);
            return BookingResponse.from(saved);
        });
    }

    public BookingResponse cancelBooking(Long bookingId) {
        Long showtimeId = bookingRepository.findShowtimeIdById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy vé id=" + bookingId));

        return executeInShowtimeTransaction(showtimeId, status -> {
            Showtime showtime = showtimeRepository.findByIdForUpdate(showtimeId)
                    .orElseThrow(() -> new ResourceNotFoundException(
                            "Không tìm thấy suất chiếu id=" + showtimeId));

            Booking booking = bookingRepository.findByIdForUpdate(bookingId)
                    .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy vé id=" + bookingId));

            if (!STATUS_CONFIRMED.equals(booking.getStatus())) {
                throw new InvalidStateException(
                        "Vé id=" + bookingId + " đang ở trạng thái " + booking.getStatus() + ", không thể huỷ");
            }

            booking.setStatus(STATUS_CANCELLED);
            showtime.setAvailableSeats(showtime.getAvailableSeats() + booking.getQuantity());

            bookingRepository.save(booking);
            showtimeRepository.save(showtime);
            return BookingResponse.from(booking);
        });
    }

    private BookingResponse executeInShowtimeTransaction(Long showtimeId, TransactionCallback<BookingResponse> action) {
        // Khoá công bằng bên ngoài transaction để các luồng xếp hàng không chiếm giữ kết nối DB khi chờ,
        // đồng thời đảm bảo transaction trước đã commit xong trước khi luồng kế tiếp đọc dữ liệu.
        ReentrantLock lock = showtimeLocks[Math.floorMod(showtimeId, LOCK_STRIPES)];
        lock.lock();
        try {
            return transactionTemplate.execute(action);
        } finally {
            lock.unlock();
        }
    }

    private long calculateTotalAmount(long unitPrice, int quantity, String memberLevel) {
        long baseAmount = Math.multiplyExact(unitPrice, (long) quantity);
        if (LEVEL_GOLD.equalsIgnoreCase(memberLevel)) {
            return (baseAmount * 4L) / 5L;
        }
        return baseAmount;
    }
}
