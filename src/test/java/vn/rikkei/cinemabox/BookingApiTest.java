package vn.rikkei.cinemabox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import vn.rikkei.cinemabox.booking.Booking;
import vn.rikkei.cinemabox.booking.BookingRepository;
import vn.rikkei.cinemabox.movie.MovieRepository;
import vn.rikkei.cinemabox.showtime.RoomRepository;
import vn.rikkei.cinemabox.showtime.Showtime;
import vn.rikkei.cinemabox.showtime.ShowtimeRepository;

@SpringBootTest
@AutoConfigureMockMvc
class BookingApiTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ShowtimeRepository showtimeRepository;

    @Autowired
    private BookingRepository bookingRepository;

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
        showtime.setStartTime(LocalDateTime.of(2026, 12, 20, 19, 30));
        showtime.setPrice(price);
        showtime.setAvailableSeats(availableSeats);
        return showtimeRepository.saveAndFlush(showtime);
    }

    @Test
    void datVeThanhCong_khachStandard_tra201VaTruGhe() throws Exception {
        Showtime showtime = createTestShowtime(80_000L, 100);

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 2, "showtimeId": %d, "quantity": 2 }
                                """.formatted(showtime.getId())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andExpect(jsonPath("$.customerId").value(2))
                .andExpect(jsonPath("$.showtimeId").value(showtime.getId()))
                .andExpect(jsonPath("$.quantity").value(2))
                .andExpect(jsonPath("$.totalAmount").value(160_000))
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.paymentRef").isNotEmpty())
                .andExpect(jsonPath("$.createdAt").isNotEmpty());

        Showtime updated = showtimeRepository.findById(showtime.getId()).orElseThrow();
        assertThat(updated.getAvailableSeats()).isEqualTo(98);
    }

    @Test
    void datVeThanhCong_khachGold_giam20PhanTramVaLamTronXuong() throws Exception {
        // 99_999 * 1 * 0.8 = 79_999.2 -> làm tròn xuống tới đồng là 79_999
        Showtime oddPriceShowtime = createTestShowtime(99_999L, 10);

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 1, "showtimeId": %d, "quantity": 1 }
                                """.formatted(oddPriceShowtime.getId())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.totalAmount").value(79_999))
                .andExpect(jsonPath("$.status").value("CONFIRMED"));

        // 250_000 * 5 * 0.8 = 1_000_000 (vừa đúng hạn mức thanh toán nên vẫn thành công)
        Showtime boundaryShowtime = createTestShowtime(250_000L, 10);

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 1, "showtimeId": %d, "quantity": 5 }
                                """.formatted(boundaryShowtime.getId())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.totalAmount").value(1_000_000))
                .andExpect(jsonPath("$.status").value("CONFIRMED"));
    }

    @Test
    void datVeSaiDuLieuDauVao_tra400ValidationFailed() throws Exception {
        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.path").value("/api/bookings"))
                .andExpect(jsonPath("$.details.length()").value(3));

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 2, "showtimeId": 9, "quantity": 0 }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details[0].field").value("quantity"));

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 2, "showtimeId": 9, "quantity": 7 }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details[0].field").value("quantity"));

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": "abc", "showtimeId": 9, "quantity": 2 }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
    }

    @Test
    void datVeKhachHoacSuatChieuKhongTonTai_tra404NotFound() throws Exception {
        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 99999, "showtimeId": 9, "quantity": 1 }
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 2, "showtimeId": 99999, "quantity": 1 }
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));
    }

    @Test
    void datVeKhongDuGhe_tra409NotEnoughSeatsVaKhongDoiDuLieu() throws Exception {
        Showtime showtime = createTestShowtime(80_000L, 2);
        long bookingsBefore = bookingRepository.count();

        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 2, "showtimeId": %d, "quantity": 3 }
                                """.formatted(showtime.getId())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("NOT_ENOUGH_SEATS"));

        assertThat(showtimeRepository.findById(showtime.getId()).orElseThrow().getAvailableSeats()).isEqualTo(2);
        assertThat(bookingRepository.count()).isEqualTo(bookingsBefore);
    }

    @Test
    void thanhToanBiTuChoi_tra402VaHoanTacDuLieu() throws Exception {
        Showtime showtime = createTestShowtime(250_000L, 12);
        long bookingsBefore = bookingRepository.count();

        // 250_000 * 5 = 1_250_000 > 1_000_000 -> FakePaymentGateway ném PaymentFailedException
        mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 2, "showtimeId": %d, "quantity": 5 }
                                """.formatted(showtime.getId())))
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.status").value(402))
                .andExpect(jsonPath("$.error").value("PAYMENT_FAILED"))
                .andExpect(jsonPath("$.path").value("/api/bookings"));

        Showtime after = showtimeRepository.findById(showtime.getId()).orElseThrow();
        assertThat(after.getAvailableSeats()).isEqualTo(12);
        assertThat(bookingRepository.count()).isEqualTo(bookingsBefore);

        List<Booking> confirmedForShowtime = bookingRepository.findAll().stream()
                .filter(b -> b.getShowtime().getId().equals(showtime.getId()) && "CONFIRMED".equals(b.getStatus()))
                .toList();
        assertThat(confirmedForShowtime).isEmpty();
    }

    @Test
    void huyVeConfirmed_tra200TraGheVaChanHuyLanHai() throws Exception {
        Showtime showtime = createTestShowtime(90_000L, 10);

        MvcResult createResult = mvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                { "customerId": 2, "showtimeId": %d, "quantity": 3 }
                                """.formatted(showtime.getId())))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode created = objectMapper.readTree(createResult.getResponse().getContentAsString());
        long bookingId = created.get("id").asLong();
        String paymentRef = created.get("paymentRef").asText();

        assertThat(showtimeRepository.findById(showtime.getId()).orElseThrow().getAvailableSeats()).isEqualTo(7);

        mvc.perform(post("/api/bookings/{id}/cancel", bookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(bookingId))
                .andExpect(jsonPath("$.customerId").value(2))
                .andExpect(jsonPath("$.showtimeId").value(showtime.getId()))
                .andExpect(jsonPath("$.quantity").value(3))
                .andExpect(jsonPath("$.totalAmount").value(270_000))
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.paymentRef").value(paymentRef));

        assertThat(showtimeRepository.findById(showtime.getId()).orElseThrow().getAvailableSeats()).isEqualTo(10);

        // Huỷ lại lần nữa -> 409 INVALID_STATE, không cộng thêm ghế
        mvc.perform(post("/api/bookings/{id}/cancel", bookingId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("INVALID_STATE"));

        assertThat(showtimeRepository.findById(showtime.getId()).orElseThrow().getAvailableSeats()).isEqualTo(10);

        // Huỷ vé không tồn tại -> 404 NOT_FOUND
        mvc.perform(post("/api/bookings/999999/cancel"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));
    }

    @Test
    void rangBuocCsdl_khongChoPhepAvailableSeatsAm() {
        Showtime showtime = createTestShowtime(80_000L, 1);

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE showtimes SET available_seats = -1 WHERE id = ?", showtime.getId()))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(showtimeRepository.findById(showtime.getId()).orElseThrow().getAvailableSeats()).isEqualTo(1);
    }
}
