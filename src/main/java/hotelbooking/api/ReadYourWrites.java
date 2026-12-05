package hotelbooking.api;

import hotelbooking.reservations.BookingService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Function;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.util.WebUtils;

// P12: read your own writes. After a guest books or cancels, her reads go to the primary for a few
// seconds, because the replica may not have her change yet. Everyone else keeps reading the replica.
//
// The note lives in a cookie on the guest's side, not in this process: it comes back with her next
// request to whichever instance answers it, and it ends with her session - open the site on another
// device and she is a new reader, like everybody else.
public class ReadYourWrites {
    // P12: the two databases a read can go to. The primary takes every write and always has the
    // latest answer; the replica copies the primary a moment later and takes the reads that may be
    // a moment old.
    public enum ReadFrom { REPLICA, PRIMARY }

    // What a read answered, and which database actually answered it: the wiring may send a read to
    // the primary when the replica cannot be reached.
    public record ReadAnswer(ResponseEntity<?> result, ReadFrom from) {}

    // Runs one read on the database it was asked for. Main decides what the two databases are.
    @FunctionalInterface
    public interface ReadWork {
        ReadAnswer run(ReadFrom wanted, Function<BookingService, ResponseEntity<?>> work);
    }

    public static final String COOKIE_NAME = "hotel-wrote-at";

    private final Clock clock;
    private final Duration window;

    public ReadYourWrites(Clock clock, Duration window) {
        this.clock = clock;
        this.window = window;
    }

    public Duration window() {
        return window;
    }

    // Called after a booking or a cancel has been saved on the primary.
    public void remember(HttpServletResponse response) {
        ResponseCookie note = ResponseCookie.from(COOKIE_NAME, String.valueOf(clock.millis()))
            .maxAge(window).path("/").sameSite("Lax").httpOnly(true).build();
        response.addHeader(HttpHeaders.SET_COOKIE, note.toString());
    }

    // The primary while her note is younger than the window, the replica otherwise. A note this
    // server cannot read is no note: the worst a forged cookie can do is send its own reads to the
    // primary.
    public ReadFrom choose(HttpServletRequest request) {
        Cookie note = WebUtils.getCookie(request, COOKIE_NAME);
        Long wroteAtMs = note == null ? null : parseMillis(note.getValue());
        if (wroteAtMs == null) return ReadFrom.REPLICA;

        Duration age = Duration.between(Instant.ofEpochMilli(wroteAtMs), clock.instant());
        return age.compareTo(window) < 0 ? ReadFrom.PRIMARY : ReadFrom.REPLICA;
    }

    // A whole number of milliseconds written only in digits, otherwise null. Long.parseLong alone
    // would also take a sign; a number too large for a long is no time this server wrote.
    private static Long parseMillis(String text) {
        if (!text.matches("[0-9]+")) return null;
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException tooLarge) {
            return null;
        }
    }
}
