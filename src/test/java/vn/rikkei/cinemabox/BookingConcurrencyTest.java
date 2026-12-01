package vn.rikkei.cinemabox;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import vn.rikkei.cinemabox.booking.BookingRequest;
import vn.rikkei.cinemabox.movie.MovieRepository;
import vn.rikkei.cinemabox.showtime.RoomRepository;
import vn.rikkei.cinemabox.showtime.Showtime;
import vn.rikkei.cinemabox.showtime.ShowtimeRepository;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:cinemabox_concurrency;DB_CLOSE_DELAY=-1;MODE=MySQL;LOCK_TIMEOUT=10000"
})
class BookingConcurrencyTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ShowtimeRepository showtimeRepository;

    @Autowired
    private MovieRepository movieRepository;

    @Autowired
    private RoomRepository roomRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Showtime createTestShowtime(long price, int availableSeats) {
        Showtime showtime = new Showtime();
        showtime.setMovie(movieRepository.findById(1L).orElseThrow());
        showtime.setRoom(roomRepository.findById(1L).orElseThrow());
        showtime.setStartTime(LocalDateTime.of(2026, 12, 21, 20, 0));
        showtime.setPrice(price);
        showtime.setAvailableSeats(availableSeats);
        return showtimeRepository.saveAndFlush(showtime);
    }

    private ResponseEntity<String> postBooking(long customerId, long showtimeId, int quantity) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<BookingRequest> entity = new HttpEntity<>(
                new BookingRequest(customerId, showtimeId, quantity), headers);
        return restTemplate.postForEntity("/api/bookings", entity, String.class);
    }

    private <T> List<T> runConcurrently(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch ready = new CountDownLatch(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>(tasks.size());

        try {
            for (Callable<T> task : tasks) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(10, TimeUnit.SECONDS);
                    return task.call();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<T> results = new ArrayList<>(tasks.size());
            for (Future<T> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private void assertSeatInvariantAndPaymentRefs(long showtimeId, int initialSeats, int expectedAvailableSeats) {
        Showtime after = showtimeRepository.findById(showtimeId).orElseThrow();
        assertThat(after.getAvailableSeats()).isGreaterThanOrEqualTo(0);
        if (expectedAvailableSeats >= 0) {
            assertThat(after.getAvailableSeats()).isEqualTo(expectedAvailableSeats);
        }

        List<Map<String, Object>> confirmedRows = jdbcTemplate.queryForList(
                "SELECT quantity, payment_ref FROM bookings WHERE showtime_id = ? AND status = 'CONFIRMED'",
                showtimeId);

        int confirmedSeatsSum = 0;
        for (Map<String, Object> row : confirmedRows) {
            confirmedSeatsSum += ((Number) row.get("quantity")).intValue();
            String paymentRef = (String) row.get("payment_ref");
            assertThat(paymentRef).isNotBlank().startsWith("PAY-");
        }

        assertThat(initialSeats).isEqualTo(after.getAvailableSeats() + confirmedSeatsSum);
    }

    @Test
    void nhieuLuongDatCungLuc_khongBanVuotGheVaDatDuSoGheConLai() throws Exception {
        int initialSeats = 10;
        Showtime showtime = createTestShowtime(100_000L, initialSeats);

        List<Callable<ResponseEntity<String>>> tasks = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            tasks.add(() -> postBooking(2L, showtime.getId(), 1));
        }

        List<ResponseEntity<String>> responses = runConcurrently(tasks);

        long createdCount = responses.stream().filter(r -> r.getStatusCode().value() == 201).count();
        long conflictCount = responses.stream().filter(r -> r.getStatusCode().value() == 409).count();

        assertThat(createdCount).isEqualTo(10);
        assertThat(conflictCount).isEqualTo(20);
        assertThat(createdCount + conflictCount).isEqualTo(30);

        for (ResponseEntity<String> r : responses) {
            if (r.getStatusCode().value() == 409) {
                JsonNode err = objectMapper.readTree(r.getBody());
                assertThat(err.get("error").asText()).isEqualTo("NOT_ENOUGH_SEATS");
            }
        }

        assertSeatInvariantAndPaymentRefs(showtime.getId(), initialSeats, 0);
    }

    @Test
    void nhieuLuongDatCungLuc_lanRequestThanhToanLoi_khiConDuGhe() throws Exception {
        int initialSeats = 40;
        Showtime showtime = createTestShowtime(250_000L, initialSeats);

        List<Callable<ResponseEntity<String>>> tasks = new ArrayList<>();
        // 10 request thất bại thanh toán (250_000 * 5 = 1_250_000 > 1_000_000)
        for (int i = 0; i < 10; i++) {
            tasks.add(() -> postBooking(2L, showtime.getId(), 5));
        }
        // 10 request hợp lệ (250_000 * 2 = 500_000 <= 1_000_000)
        for (int i = 0; i < 10; i++) {
            tasks.add(() -> postBooking(2L, showtime.getId(), 2));
        }

        List<ResponseEntity<String>> responses = runConcurrently(tasks);

        long createdCount = responses.stream().filter(r -> r.getStatusCode().value() == 201).count();
        long paymentFailedCount = responses.stream().filter(r -> r.getStatusCode().value() == 402).count();

        assertThat(createdCount).isEqualTo(10);
        assertThat(paymentFailedCount).isEqualTo(10);

        for (ResponseEntity<String> r : responses) {
            if (r.getStatusCode().value() == 402) {
                JsonNode err = objectMapper.readTree(r.getBody());
                assertThat(err.get("error").asText()).isEqualTo("PAYMENT_FAILED");
            }
        }

        assertSeatInvariantAndPaymentRefs(showtime.getId(), initialSeats, 20);
    }

    @Test
    void nhieuLuongDatCungLuc_lanRequestThanhToanLoi_khiTranhChapGheSatNut() throws Exception {
        int initialSeats = 10;
        Showtime showtime = createTestShowtime(250_000L, initialSeats);

        List<Callable<ResponseEntity<String>>> tasks = new ArrayList<>();
        // 12 request vượt hạn mức thanh toán (qty=5) xen kẽ với 10 request hợp lệ (qty=2)
        for (int i = 0; i < 12; i++) {
            tasks.add(() -> postBooking(2L, showtime.getId(), 5));
        }
        for (int i = 0; i < 10; i++) {
            tasks.add(() -> postBooking(2L, showtime.getId(), 2));
        }

        List<ResponseEntity<String>> responses = runConcurrently(tasks);

        long createdCount = responses.stream().filter(r -> r.getStatusCode().value() == 201).count();
        long otherValidErrors = responses.stream()
                .filter(r -> r.getStatusCode().value() == 402 || r.getStatusCode().value() == 409)
                .count();

        // Dù có 12 request lỗi thanh toán xen vào, đủ 5 request hợp lệ (qty=2) vẫn phải đặt được hết 10 ghế
        assertThat(createdCount).isEqualTo(5);
        assertThat(createdCount + otherValidErrors).isEqualTo(22);

        for (ResponseEntity<String> r : responses) {
            int code = r.getStatusCode().value();
            if (code == 402) {
                assertThat(objectMapper.readTree(r.getBody()).get("error").asText()).isEqualTo("PAYMENT_FAILED");
            } else if (code == 409) {
                assertThat(objectMapper.readTree(r.getBody()).get("error").asText()).isEqualTo("NOT_ENOUGH_SEATS");
            }
        }

        assertSeatInvariantAndPaymentRefs(showtime.getId(), initialSeats, 0);
    }

    @Test
    void huyVeVaDatVeDongThoi_chanHuyTrungVaGiuDungTongGhe() throws Exception {
        int initialSeats = 10;
        Showtime showtime = createTestShowtime(80_000L, initialSeats);

        long b1 = objectMapper.readTree(postBooking(2L, showtime.getId(), 2).getBody()).get("id").asLong();
        long b2 = objectMapper.readTree(postBooking(2L, showtime.getId(), 2).getBody()).get("id").asLong();
        postBooking(2L, showtime.getId(), 2);
        postBooking(2L, showtime.getId(), 2);
        // Hiện còn 2 ghế trống, đã bán 8 ghế CONFIRMED.

        List<Callable<ResponseEntity<String>>> tasks = new ArrayList<>();
        // 2 luồng cùng huỷ vé b1, 2 luồng cùng huỷ vé b2
        tasks.add(() -> restTemplate.postForEntity("/api/bookings/" + b1 + "/cancel", null, String.class));
        tasks.add(() -> restTemplate.postForEntity("/api/bookings/" + b1 + "/cancel", null, String.class));
        tasks.add(() -> restTemplate.postForEntity("/api/bookings/" + b2 + "/cancel", null, String.class));
        tasks.add(() -> restTemplate.postForEntity("/api/bookings/" + b2 + "/cancel", null, String.class));
        // 4 luồng đặt thêm qty=2 song song
        for (int i = 0; i < 4; i++) {
            tasks.add(() -> postBooking(2L, showtime.getId(), 2));
        }

        List<ResponseEntity<String>> responses = runConcurrently(tasks);

        List<ResponseEntity<String>> b1CancelResponses = responses.subList(0, 2);
        List<ResponseEntity<String>> b2CancelResponses = responses.subList(2, 4);
        List<ResponseEntity<String>> newBookingResponses = responses.subList(4, 8);

        assertThat(b1CancelResponses.stream().filter(r -> r.getStatusCode().value() == 200).count()).isEqualTo(1);
        assertThat(b1CancelResponses.stream().filter(r -> r.getStatusCode().value() == 409).count()).isEqualTo(1);
        assertThat(b2CancelResponses.stream().filter(r -> r.getStatusCode().value() == 200).count()).isEqualTo(1);
        assertThat(b2CancelResponses.stream().filter(r -> r.getStatusCode().value() == 409).count()).isEqualTo(1);

        assertThat(newBookingResponses.stream()
                .allMatch(r -> r.getStatusCode().value() == 201 || r.getStatusCode().value() == 409)).isTrue();

        assertSeatInvariantAndPaymentRefs(showtime.getId(), initialSeats, -1);
    }
}
