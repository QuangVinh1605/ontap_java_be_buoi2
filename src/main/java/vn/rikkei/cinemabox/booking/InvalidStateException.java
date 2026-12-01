package vn.rikkei.cinemabox.booking;

/** Ném ra khi trạng thái đặt vé không hợp lệ cho thao tác hiện tại. */
public class InvalidStateException extends RuntimeException {

    public InvalidStateException(String message) {
        super(message);
    }
}
