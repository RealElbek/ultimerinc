package hotelbooking.api;

import hotelbooking.api.ReadYourWrites.ReadAnswer;
import hotelbooking.api.ReadYourWrites.ReadFrom;
import hotelbooking.api.ReadYourWrites.ReadWork;
import hotelbooking.notifications.CountingNotificationSender;
import hotelbooking.reservations.BookingResult;
import hotelbooking.reservations.BookingService;
import hotelbooking.reservations.DateRange;
import hotelbooking.reservations.Guest;
import hotelbooking.reservations.IdempotencyStore;
import hotelbooking.reservations.KeyClaim;
import hotelbooking.reservations.Reservation;
import hotelbooking.reservations.ReservationStatus;
import hotelbooking.rooms.Room;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// The HTTP API: four endpoints that turn HTTP requests into BookingService calls and back,
// GET /stats with what the searches cost, and the cache for the search. It lives outside the four
// modules and uses only their public contracts; Main decides which store the endpoints use,
// through the unit of work.
@RestController
public class HotelApi {
    // Runs one request's work with a BookingService and the store of idempotency keys, then saves
    // whatever changed. P11 gives the two the same transaction, so a key and the booking it
    // produced are written together or not at all.
    @FunctionalInterface
    public interface UnitOfWork {
        ResponseEntity<?> run(BiFunction<BookingService, IdempotencyStore, ResponseEntity<?>> work);
    }

    static final List<String> FIELDS = List.of("guestName", "guestEmail", "room", "checkIn", "checkOut");
    static final String BODY_DETAIL = "The body must be JSON with guestName, guestEmail, room, checkIn and checkOut.";
    static final String DATE_DETAIL = "checkIn and checkOut must be dates such as 2026-11-12.";

    record RoomJson(String number, String type) {}
    record Availability(String checkIn, String checkOut, List<RoomJson> rooms, String next) {}
    record Booked(String id, String status, boolean notificationFailed) {}
    record ReservationJson(String id, String room, String checkIn, String checkOut, String status) {}
    // Problem details (RFC 9457): every error has the same three keys.
    record Problem(String title, int status, String detail) {}

    private final List<Room> rooms;
    private final UnitOfWork unitOfWork;
    private final ReadWork reads;
    private final ReadYourWrites ownWrites;
    private final Stats stats;
    private final AvailabilityCache cache;
    private final CountingNotificationSender notifications;

    public HotelApi(List<Room> rooms, UnitOfWork unitOfWork, ReadWork reads, ReadYourWrites ownWrites,
                    Stats stats, AvailabilityCache cache) {
        this(rooms, unitOfWork, reads, ownWrites, stats, cache, null);
    }

    public HotelApi(List<Room> rooms, UnitOfWork unitOfWork, ReadWork reads, ReadYourWrites ownWrites,
                    Stats stats, AvailabilityCache cache, CountingNotificationSender notifications) {
        this.rooms = rooms;
        this.unitOfWork = unitOfWork;
        this.reads = reads;
        this.ownWrites = ownWrites;
        this.stats = stats;
        this.cache = cache;
        this.notifications = notifications;
    }

    // P12b: public, because Main answers with a problem too when the two databases cannot both commit.
    public static ResponseEntity<?> problem(int status, String title, String detail) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(new Problem(title, status, detail));
    }

    // P12: names the database that answered a read, so a reader can see where her answer came from.
    public static final String READ_FROM_HEADER = "Hotel-Read-From";

    private static ResponseEntity<?> answered(HttpServletResponse response, ReadAnswer answer) {
        response.setHeader(READ_FROM_HEADER, answer.from() == ReadFrom.PRIMARY ? "primary" : "replica");
        return answer.result();
    }

    // P11: the fingerprint of what this request asked for. The fields are joined with | in this
    // exact order, and nothing that changes between attempts goes in - so two attempts at one
    // booking hash the same, and a different booking does not.
    public static String requestHash(String guestName, String guestEmail, String room, String checkIn, String checkOut) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5")
                .digest(String.join("|", guestName, guestEmail, room, checkIn, checkOut).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            // Every Java runtime is required to provide MD5, so this cannot happen.
            throw new IllegalStateException(impossible);
        }
    }

    // A date written exactly like 2026-11-12, otherwise null.
    static LocalDate parseDate(Object text) {
        if (!(text instanceof String date) || !date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) return null;
        try {
            return LocalDate.parse(date);
        } catch (DateTimeParseException notADate) {
            return null;
        }
    }

    // Turns a booking answer into an HTTP status code and a JSON body (L04).
    static ResponseEntity<?> toHttp(BookingResult result) {
        return switch (result.outcome()) {
            case "Accepted" -> ResponseEntity.status(201).body(new Booked(result.reservationId(), "Confirmed", result.notificationFailed()));
            case "Unavailable" -> problem(409, "Unavailable", "The room is booked for at least one night of this stay.");
            // P12b: the deposit is taken with the booking, so a deposit that cannot be taken is an answer too.
            case "DepositDeclined" -> problem(402, "DepositDeclined", "The deposit for this stay could not be taken.");
            case "PaymentsUnavailable" -> problem(503, "NotBooked", "The payments database did not answer, so nothing was booked.");
            default -> problem(400, "InvalidDates", "checkOut must be after checkIn.");
        };
    }

    // Cursor pagination (L04): the free rooms after the last one the client has seen, in text order.
    static ResponseEntity<?> toPage(List<Room> free, String checkIn, String checkOut, String size, String after) {
        List<Room> rest = free.stream().filter(room -> room.number().compareTo(after) > 0)
            .sorted(Comparator.comparing(Room::number)).toList();
        List<Room> page = rest.stream().limit(Integer.parseInt(size)).toList();
        String next = rest.size() > page.size() ? page.get(page.size() - 1).number() : null;
        return ResponseEntity.ok(new Availability(checkIn, checkOut, page.stream().map(room -> new RoomJson(room.number(), room.type())).toList(), next));
    }

    @GetMapping(value = "/openapi.yaml", produces = "application/yaml")
    public String contract() throws IOException {
        return Files.readString(Path.of("docs/openapi.yaml"));
    }

    @GetMapping("/stats")
    public ResponseEntity<?> readStats() {
        return ResponseEntity.ok(notifications == null ? stats.counts() : stats.counts(notifications.counts()));
    }

    @GetMapping("/rooms/availability")
    public ResponseEntity<?> findFreeRooms(@RequestParam(required = false) String checkIn, @RequestParam(required = false) String checkOut,
                                           @RequestParam(required = false) String limit, @RequestParam(defaultValue = "") String after,
                                           HttpServletRequest request, HttpServletResponse response) {
        LocalDate start = parseDate(checkIn);
        LocalDate end = parseDate(checkOut);
        if (start == null || end == null) return problem(400, "InvalidDates", DATE_DETAIL);
        DateRange stay = new DateRange(start, end);
        if (!stay.isValid()) return problem(400, "InvalidDates", "checkOut must be after checkIn.");
        String size = limit == null ? "20" : limit;
        if (!size.matches("[0-9]{1,3}") || Integer.parseInt(size) < 1 || Integer.parseInt(size) > 100) {
            return problem(400, "InvalidRequest", "limit must be a whole number from 1 to 100.");
        }

        stats.searches.incrementAndGet();
        // Cache-aside (L04): Redis first; only on a miss ask PostgreSQL, then keep a copy.
        String key = cache.key(checkIn, checkOut);
        String cached = cache.get(key);
        if (cached != null) {
            stats.cacheHits.incrementAndGet();
            List<String> numbers = List.of(cached.split(","));
            return toPage(rooms.stream().filter(room -> numbers.contains(room.number())).toList(), checkIn, checkOut, size, after);
        }
        stats.cacheMisses.incrementAndGet();
        // P12: a search may be a moment old, so it reads the replica - unless this guest has just
        // written, in which case it reads the primary and caches what the primary says.
        return answered(response, reads.run(ownWrites.choose(request), service -> {
            List<Room> free = service.findFreeRooms(stay);
            cache.set(key, free.stream().map(Room::number).sorted().collect(Collectors.joining(",")));
            return toPage(free, checkIn, checkOut, size, after);
        }));
    }

    // P12: one reservation - the guest's booking page. It reads the replica, except for a guest who
    // has just written: she reads the primary, which certainly has her booking.
    @GetMapping("/reservations/{id}")
    public ResponseEntity<?> findReservation(@PathVariable String id, HttpServletRequest request, HttpServletResponse response) {
        return answered(response, reads.run(ownWrites.choose(request), service -> {
            Reservation found = service.findReservation(id);
            if (found == null) return problem(404, "NotFound", "There is no reservation " + id + ".");
            return ResponseEntity.ok(new ReservationJson(found.id(), found.room().number(),
                found.stay().checkIn().toString(), found.stay().checkOut().toString(),
                found.status() == ReservationStatus.CONFIRMED ? "Confirmed" : "Cancelled"));
        }));
    }

    @PostMapping("/reservations")
    public ResponseEntity<?> reserve(@RequestBody(required = false) Map<String, Object> body,
                                     @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                     HttpServletResponse response) {
        if (body == null || !FIELDS.stream().allMatch(field -> body.get(field) instanceof String text && !text.isEmpty())) {
            return problem(400, "InvalidRequest", BODY_DETAIL);
        }
        LocalDate start = parseDate(body.get("checkIn"));
        LocalDate end = parseDate(body.get("checkOut"));
        if (start == null || end == null) return problem(400, "InvalidDates", DATE_DETAIL);
        Room room = rooms.stream().filter(candidate -> candidate.number().equals(body.get("room"))).findFirst().orElse(null);
        if (room == null) return problem(400, "UnknownRoom", "There is no room " + body.get("room") + ".");

        Guest guest = new Guest((String) body.get("guestName"), (String) body.get("guestEmail"));
        // P11: no Idempotency-Key header means exactly the P10 behaviour. Only a request that
        // carries one takes the new path.
        String hash = requestHash((String) body.get("guestName"), (String) body.get("guestEmail"),
            (String) body.get("room"), (String) body.get("checkIn"), (String) body.get("checkOut"));

        ResponseEntity<?> answer = unitOfWork.run((service, keys) -> {
            if (key == null) return toHttp(service.reserve(guest, room, new DateRange(start, end)));

            // 1. Claim the key. The database decides who was first.
            KeyClaim claim = keys.claim(key, hash);
            if (!claim.claimed()) {
                // 2. Seen before. Is it the same request, or the same key on a different one?
                if (!claim.storedHash().equals(hash)) {
                    return problem(422, "IdempotencyKeyReused", "This key was used for a different request.");
                }
                return ResponseEntity.status(201).body(new Booked(claim.storedReservationId(), "Confirmed", false));
            }

            // 3. A new key: do the booking exactly as P10 does.
            BookingResult booking = service.reserve(guest, room, new DateRange(start, end));
            if (booking.outcome().equals("Accepted") && booking.reservationId() != null) {
                keys.complete(key, booking.reservationId()); // 4. the key now answers for this reservation
            } else {
                keys.release(key);                           // refused: let a later attempt try again
            }
            return toHttp(booking);
        });
        if (answer.getStatusCode().value() == 201) {
            cache.invalidate();             // after the unit of work: the booking is saved in PostgreSQL
            ownWrites.remember(response);   // P12: her next reads go to the primary for a while
        }
        return answer;
    }

    @DeleteMapping("/reservations/{id}")
    public ResponseEntity<?> cancel(@PathVariable String id, HttpServletResponse response) {
        ResponseEntity<?> answer = unitOfWork.run((service, keys) -> service.cancel(id)
            ? ResponseEntity.noContent().build()
            : problem(404, "NotFound", "There is no confirmed reservation " + id + "."));
        if (answer.getStatusCode().value() == 204) {
            cache.invalidate();             // after the unit of work: the cancel is saved in PostgreSQL
            ownWrites.remember(response);   // P12: as for a booking
        }
        return answer;
    }

    // A body that is not JSON at all.
    @ExceptionHandler({HttpMessageNotReadableException.class, HttpMediaTypeNotSupportedException.class})
    public ResponseEntity<?> notJson() {
        return problem(400, "InvalidRequest", BODY_DETAIL);
    }
}
