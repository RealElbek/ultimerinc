package hotelbooking;

// The eleven API tests: HTTP in, HTTP out, with the reservations in a list and the cache in a map.
// The two P09 tests are the last two: they are about what happens when two bookings for the same
// room and the same nights are made at the same moment.
//
// The list store keeps the same promise PostgreSQL's exclusion constraint keeps - save throws
// OverlapRejectedException rather than double-booking a room - so these tests need neither Docker
// nor a database, and they still test the rule the constraint protects.
// Run them with the other tests from the hotel-booking folder:  mvn -q test
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import hotelbooking.api.AvailabilityCache;
import hotelbooking.api.CountingReservationStore;
import hotelbooking.api.HotelApi;
import hotelbooking.api.ReadYourWrites;
import hotelbooking.api.ReadYourWrites.ReadAnswer;
import hotelbooking.api.ReadYourWrites.ReadFrom;
import hotelbooking.api.Retry;
import hotelbooking.api.Stats;
import hotelbooking.notifications.Confirmation;
import hotelbooking.notifications.NotificationCounts;
import hotelbooking.notifications.internal.EmailNotificationSender;
import hotelbooking.notifications.internal.QueuedNotificationSender;
import hotelbooking.payments.internal.InMemoryPaymentService;
import hotelbooking.reservations.BookingResult;
import hotelbooking.reservations.BookingService;
import hotelbooking.reservations.DateRange;
import hotelbooking.reservations.Guest;
import hotelbooking.reservations.OverlapRejectedException;
import hotelbooking.reservations.Reservation;
import hotelbooking.reservations.internal.InMemoryIdempotencyStore;
import hotelbooking.reservations.internal.InMemoryReservationStore;
import hotelbooking.rooms.Room;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ApiTests {
    static final List<Room> ROOMS = List.of(new Room("R7", "Standard"), new Room("R8", "Deluxe"));
    static final String SEARCH = "/rooms/availability?checkIn=2026-11-12&checkOut=2026-11-14";
    static final DateRange NOV_12_14 = new DateRange(LocalDate.of(2026, 11, 12), LocalDate.of(2026, 11, 14));
    static final String MAYA = """
        {"guestName":"Maya","guestEmail":"maya@example.com","room":"R7","checkIn":"2026-11-12","checkOut":"2026-11-14"}""";
    static final String BOTH_FREE = """
        {"checkIn":"2026-11-12","checkOut":"2026-11-14","rooms":[{"number":"R7","type":"Standard"},{"number":"R8","type":"Deluxe"}],"next":null}""";
    static final String ONLY_R8 = """
        {"checkIn":"2026-11-12","checkOut":"2026-11-14","rooms":[{"number":"R8","type":"Deluxe"}],"next":null}""";
    static final String OMAR = """
        {"guestName":"Omar","guestEmail":"omar@example.com","room":"R7","checkIn":"2026-11-13","checkOut":"2026-11-15"}""";

    // Redis's three commands on a map. The tests run in a second, so the 30 s TTL never ends.
    static class InMemoryKeyValueStore implements AvailabilityCache.KeyValueStore {
        private final Map<String, String> values = new HashMap<>();

        @Override
        public String get(String key) {
            return values.get(key);
        }

        @Override
        public void set(String key, String value, int ttlSeconds) {
            values.put(key, value);
        }

        @Override
        public void increment(String key) {
            values.put(key, String.valueOf(Long.parseLong(values.getOrDefault(key, "0")) + 1));
        }
    }

    // The web app with the in-memory store and cache; MockMvc sends requests to it without a network.
    static MockMvc newApp() {
        return newApp(new InMemoryReservationStore());
    }

    // The store is handed in so a test can count what was actually saved.
    static MockMvc newApp(InMemoryReservationStore store) {
        return newApp(store, false, Clock.systemUTC());
    }

    // P12b: payments holds the guests' accounts; pass your own to look at them afterwards.
    static MockMvc newApp(InMemoryReservationStore store, InMemoryPaymentService payments) {
        return newApp(store, false, Clock.systemUTC(), payments);
    }

    static MockMvc newApp(InMemoryReservationStore store, boolean replicaIsBehind, Clock clock) {
        return newApp(store, replicaIsBehind, clock, new InMemoryPaymentService(InMemoryPaymentService.STARTING_BALANCES));
    }

    // P12: replicaIsBehind gives the app a replica that never receives a write - a replica whose
    // replay is paused, as Step 3 pauses the real one. Otherwise the replica is the primary's own
    // store: a replica that is never behind, which is what every test before P12 assumes.
    static MockMvc newApp(InMemoryReservationStore store, boolean replicaIsBehind, Clock clock, InMemoryPaymentService payments) {
        Stats stats = new Stats();
        BookingService service = new BookingService(ROOMS, new CountingReservationStore(store, stats), payments,
            new EmailNotificationSender());
        BookingService replica = replicaIsBehind
            ? new BookingService(ROOMS, new CountingReservationStore(new InMemoryReservationStore(), stats), payments,
                new EmailNotificationSender())
            : service;
        InMemoryIdempotencyStore keys = new InMemoryIdempotencyStore(); // one store for the whole test, as one table serves a whole run
        return MockMvcBuilders.standaloneSetup(new HotelApi(ROOMS,
            work -> work.apply(service, keys), // a list in memory has nothing to save at the end of a request
            (wanted, work) -> new ReadAnswer(work.apply(wanted == ReadFrom.PRIMARY ? service : replica), wanted),
            new ReadYourWrites(clock, Duration.ofSeconds(5)),
            stats, new AvailabilityCache(new InMemoryKeyValueStore()))).build();
    }

    @Test
    void searchAnswers200WithTheFreeRooms() throws Exception {
        newApp().perform(get(SEARCH))
            .andExpect(status().isOk())
            .andExpect(content().string("""
                {"checkIn":"2026-11-12","checkOut":"2026-11-14","rooms":[{"number":"R7","type":"Standard"},{"number":"R8","type":"Deluxe"}],"next":null}"""));
    }

    @Test
    void bookingAnswers201Then409ForASharedNight() throws Exception {
        MockMvc app = newApp();
        app.perform(post("/reservations").contentType(MediaType.APPLICATION_JSON).content(MAYA))
            .andExpect(status().isCreated())
            .andExpect(content().string("""
                {"id":"R101","status":"Confirmed","notificationFailed":false}"""));
        app.perform(post("/reservations").contentType(MediaType.APPLICATION_JSON).content(OMAR))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.title").value("Unavailable"));
    }

    @Test
    void wrongDatesAnswer400WithProblemDetails() throws Exception {
        newApp().perform(post("/reservations").contentType(MediaType.APPLICATION_JSON).content(MAYA.replace("\"checkOut\":\"2026-11-14\"", "\"checkOut\":\"2026-11-12\"")))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(content().string("""
                {"title":"InvalidDates","status":400,"detail":"checkOut must be after checkIn."}"""));
    }

    @Test
    void cancelAnswers204Then404() throws Exception {
        MockMvc app = newApp();
        app.perform(post("/reservations").contentType(MediaType.APPLICATION_JSON).content(MAYA));
        app.perform(delete("/reservations/R101")).andExpect(status().isNoContent());
        app.perform(delete("/reservations/R101"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.title").value("NotFound"));
    }

    @Test
    void theSecondSearchIsAnsweredByTheCache() throws Exception {
        MockMvc app = newApp();
        String first = app.perform(get(SEARCH)).andReturn().getResponse().getContentAsString();
        String second = app.perform(get(SEARCH)).andReturn().getResponse().getContentAsString();
        assertEquals(first, second);
        app.perform(get("/stats")).andExpect(content().string("""
            {"searches":2,"databaseQueries":2,"cacheHits":1,"cacheMisses":1}"""));
    }

    @Test
    void aBookingAndACancelMakeTheNextSearchFresh() throws Exception {
        MockMvc app = newApp();
        app.perform(get(SEARCH)).andExpect(content().string(BOTH_FREE));
        app.perform(post("/reservations").contentType(MediaType.APPLICATION_JSON).content(MAYA)).andExpect(status().isCreated());
        app.perform(get(SEARCH)).andExpect(content().string(ONLY_R8));
        app.perform(delete("/reservations/R101")).andExpect(status().isNoContent());
        app.perform(get(SEARCH)).andExpect(content().string(BOTH_FREE));
    }

    // ---------------------------------------------------------------- P09
    @Test
    void two_bookings_at_the_same_moment_give_the_room_one_reservation() throws Exception {
        // Step 1's race, as a test. Both requests pass the pre-check; only one may be saved.
        InMemoryReservationStore rows = new InMemoryReservationStore();
        Stats stats = new Stats();
        BookingService service = new BookingService(ROOMS, new CountingReservationStore(rows, stats),
                new InMemoryPaymentService(InMemoryPaymentService.STARTING_BALANCES), new EmailNotificationSender(), 300);

        // Two threads, both inside the gap between the check and the save.
        var maya = CompletableFuture.supplyAsync(
                () -> service.reserve(new Guest("Maya", "maya@example.com"), ROOMS.get(0), NOV_12_14));
        var omar = CompletableFuture.supplyAsync(
                () -> service.reserve(new Guest("Omar", "omar@example.com"), ROOMS.get(0), NOV_12_14));

        var outcomes = Stream.of(maya.join(), omar.join())
                .map(BookingResult::outcome).sorted().toList();
        assertEquals(List.of("Accepted", "Unavailable"), outcomes);
        assertEquals(1, rows.countConfirmed(ROOMS.get(0), NOV_12_14));
    }

    @Test
    void the_store_refuses_an_overlapping_save_even_without_the_pre_check() {
        // The promise the exclusion constraint keeps in PostgreSQL, kept by the list store too.
        // Nothing calls hasOverlap here: save itself must refuse.
        InMemoryReservationStore store = new InMemoryReservationStore();
        store.save(new Reservation("R101", new Guest("Maya", "maya@example.com"), ROOMS.get(0), NOV_12_14));

        Reservation overlapping = new Reservation("R102", new Guest("Omar", "omar@example.com"), ROOMS.get(0),
                new DateRange(LocalDate.of(2026, 11, 13), LocalDate.of(2026, 11, 15)));
        assertThrows(OverlapRejectedException.class, () -> store.save(overlapping));
        assertEquals(1, store.countConfirmed(ROOMS.get(0), NOV_12_14));
    }

    // ---------------------------------------------------------------- P10
    static Confirmation aConfirmation(int number) {
        return new Confirmation("R" + number, "g" + number + "@example.com", "R7",
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 2));
    }

    @Test
    void a_booking_does_not_wait_for_a_slow_confirmation() {
        // The whole point of the queue: a one-second email must not cost the guest a second.
        EmailNotificationSender slow = new EmailNotificationSender(1);
        QueuedNotificationSender notifications = new QueuedNotificationSender(slow, 10, 1);

        long started = System.nanoTime();
        notifications.sendConfirmation(aConfirmation(1));
        long handedOverMs = (System.nanoTime() - started) / 1_000_000;

        assertTrue(handedOverMs < 100, "handing the email to the queue must be immediate");
        assertEquals(0, slow.sent(), "and the email has not been sent yet");
        assertEquals(1, notifications.counts().accepted());
        notifications.close(false);
    }

    @Test
    void a_burst_larger_than_the_bound_is_refused_and_counted() {
        // Thirty confirmations into a queue of ten. The exact split depends on whether the worker
        // got a turn during the burst - in Java it usually does, because its worker is a real
        // thread with nothing like a GIL holding it back - so what is asserted is what the bound
        // promises rather than a number.
        QueuedNotificationSender notifications =
                new QueuedNotificationSender(new EmailNotificationSender(1), 10, 1);

        for (int number = 0; number < 30; number++) {
            notifications.sendConfirmation(aConfirmation(number));
        }

        NotificationCounts counts = notifications.counts();
        assertEquals(30, counts.accepted() + counts.rejected());
        assertTrue(counts.queued() <= 10, "the queue never grows past its bound");
        assertTrue(counts.rejected() > 0, "and the bound really did refuse some");
        // Not an equality: a worker may be part-way through sending one job, so it is neither
        // queued nor completed yet. At most one per worker can be in flight.
        long inFlight = counts.accepted() - counts.completed() - counts.queued();
        assertTrue(inFlight >= 0 && inFlight <= 1, "at most one job per worker can be in flight");
        notifications.close(false);
    }

    @Test
    void a_drained_shutdown_finishes_everything_it_accepted() {
        EmailNotificationSender slow = new EmailNotificationSender(0.02);
        QueuedNotificationSender notifications = new QueuedNotificationSender(slow, 10, 1);
        for (int number = 0; number < 10; number++) {
            notifications.sendConfirmation(aConfirmation(number));
        }

        notifications.close(true);

        NotificationCounts counts = notifications.counts();
        assertEquals(10, counts.accepted());
        assertEquals(10, counts.completed());
        assertEquals(0, counts.queued());
        assertEquals(10, slow.sent());
    }
    // ---------------------------------------------------------------- P11: safe retries

    // A POST carrying an Idempotency-Key header, as a retry would send it.
    static MockHttpServletRequestBuilder booking(String key, String body) {
        return post("/reservations").contentType(MediaType.APPLICATION_JSON).header("Idempotency-Key", key).content(body);
    }

    @Test
    void the_same_key_twice_makes_one_booking_and_returns_the_same_id() throws Exception {
        InMemoryReservationStore store = new InMemoryReservationStore();
        MockMvc app = newApp(store);

        String first = app.perform(booking("k-7f3a", MAYA))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String retry = app.perform(booking("k-7f3a", MAYA))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();

        assertEquals(first, retry);
        assertEquals(1, store.count(), "the retry did not book again");
    }

    @Test
    void the_same_key_with_a_different_request_is_refused() throws Exception {
        InMemoryReservationStore store = new InMemoryReservationStore();
        MockMvc app = newApp(store);
        app.perform(booking("k-7f3a", MAYA));

        // The same key, but Maya now asks for R8. This is a client bug, not a retry.
        app.perform(booking("k-7f3a", MAYA.replace("\"room\":\"R7\"", "\"room\":\"R8\"")))
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.title").value("IdempotencyKeyReused"));

        assertEquals(1, store.count(), "and no second booking was made");
    }

    @Test
    void two_different_keys_make_two_bookings() throws Exception {
        InMemoryReservationStore store = new InMemoryReservationStore();
        MockMvc app = newApp(store);

        app.perform(booking("k-7f3a", MAYA)).andExpect(status().isCreated());
        app.perform(booking("k-9b21", """
            {"guestName":"Omar","guestEmail":"omar@example.com","room":"R8","checkIn":"2026-11-12","checkOut":"2026-11-14"}"""))
            .andExpect(status().isCreated());

        assertEquals(2, store.count(), "two intentions, two bookings");
    }

    @Test
    void the_retry_helper_stops_at_its_deadline() {
        AtomicInteger attempts = new AtomicInteger();
        AtomicInteger slept = new AtomicInteger();
        AtomicInteger clock = new AtomicInteger();

        // Always fails, so only the deadline can end this. The waits are fixed at the ceiling and
        // the sleeping is counted rather than done, so the test is fast and its result is exact.
        // The clock is fake too: sleeping moves it on, and the attempts here take no time.
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> Retry.<String>withBackoff(
            () -> {
                attempts.incrementAndGet();
                throw new IllegalStateException("the server never answered");
            },
            1000, ceiling -> ceiling, ms -> {
                slept.addAndGet(ms);
                clock.addAndGet(ms);
            }, clock::get));

        assertEquals("the server never answered", failure.getMessage());
        assertEquals(4, attempts.get());  // waits of 100, 200, 400 fit in 1000 ms; the 800 after the fourth does not
        assertEquals(700, slept.get());   // 100 + 200 + 400, and then it stopped

        // Now each attempt takes 300 ms to fail. This is the case the old deadline got wrong: it
        // counted only the sleeping, so it made 4 attempts and ran to 1900 ms.
        attempts.set(0);
        slept.set(0);
        clock.set(0);
        assertThrows(IllegalStateException.class, () -> Retry.<String>withBackoff(
            () -> {
                attempts.incrementAndGet();
                clock.addAndGet(300);
                throw new IllegalStateException("the server never answered");
            },
            1000, ceiling -> ceiling, ms -> {
                slept.addAndGet(ms);
                clock.addAndGet(ms);
            }, clock::get));

        assertEquals(3, attempts.get());  // ends at 300, 700, 1200; at 1200 the 400 ms wait would pass 1000 ms
        assertEquals(300, slept.get());   // 100 + 200, and then it stopped
    }

    // ---------------------------------------------------------------- P12: a replica for reads

    // A clock the test moves by hand, for the read-your-writes window.
    static class TestClock extends Clock {
        Instant now = Instant.parse("2026-11-12T09:00:00Z");

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    // A GET that sends back the cookies an earlier answer set, the way a browser would. MockMvc
    // reads them from the answer's Set-Cookie header, and sends them as the Cookie header.
    static MockHttpServletRequestBuilder read(String path, MvcResult after) {
        Cookie[] cookies = after.getResponse().getCookies();
        return cookies.length == 0 ? get(path) : get(path).cookie(cookies);
    }

    static String answeredBy(MvcResult response) {
        return response.getResponse().getHeader(HotelApi.READ_FROM_HEADER);
    }

    @Test
    void a_booking_can_be_read_back() throws Exception {
        MockMvc app = newApp();
        app.perform(post("/reservations").contentType(MediaType.APPLICATION_JSON).content(MAYA));

        app.perform(get("/reservations/R101"))
            .andExpect(status().isOk())
            .andExpect(content().string("""
                {"id":"R101","room":"R7","checkIn":"2026-11-12","checkOut":"2026-11-14","status":"Confirmed"}"""));

        app.perform(get("/reservations/R999"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.title").value("NotFound"));
    }

    @Test
    void a_guest_sees_her_own_booking_while_the_replica_is_behind() throws Exception {
        MockMvc app = newApp(new InMemoryReservationStore(), true, Clock.systemUTC());
        MvcResult booked = app.perform(post("/reservations").contentType(MediaType.APPLICATION_JSON).content(MAYA)).andReturn();

        MvcResult page = app.perform(read("/reservations/R101", booked)).andReturn();

        assertEquals(200, page.getResponse().getStatus()); // in Step 3 this is 404: the replica does not have it yet
        assertEquals("primary", answeredBy(page));
    }

    @Test
    void someone_who_has_not_written_reads_the_replica() throws Exception {
        MockMvc app = newApp(new InMemoryReservationStore(), true, Clock.systemUTC());
        app.perform(post("/reservations").contentType(MediaType.APPLICATION_JSON).content(MAYA));

        // No cookie: Omar, or Maya on her laptop. The replica answers, and it is truthfully behind.
        MvcResult page = app.perform(get("/reservations/R101")).andReturn();

        assertEquals(404, page.getResponse().getStatus());
        assertEquals("replica", answeredBy(page));
    }

    @Test
    void her_reads_go_back_to_the_replica_when_the_window_ends() throws Exception {
        TestClock clock = new TestClock();
        MockMvc app = newApp(new InMemoryReservationStore(), true, clock);
        MvcResult booked = app.perform(post("/reservations").contentType(MediaType.APPLICATION_JSON).content(MAYA)).andReturn();

        clock.now = clock.now.plusMillis(4900);
        assertEquals("primary", answeredBy(app.perform(read("/reservations/R101", booked)).andReturn()));

        clock.now = clock.now.plusMillis(200); // 5.1 s after the booking: the window has ended
        assertEquals("replica", answeredBy(app.perform(read("/reservations/R101", booked)).andReturn()));
    }

    // ---------------------------------------------------------------- P12b: a deposit with every booking
    // A booking takes 120 EUR a night from the guest's account, or is not made.

    @Test
    void a_booking_takes_the_deposit() throws Exception {
        InMemoryPaymentService payments = new InMemoryPaymentService(InMemoryPaymentService.STARTING_BALANCES);
        MockMvc app = newApp(new InMemoryReservationStore(), payments);

        // R7, 12-14 November: two nights.
        app.perform(post("/reservations").contentType(MediaType.APPLICATION_JSON).content(MAYA))
            .andExpect(status().isCreated());

        assertEquals(Map.of("R101", BigDecimal.valueOf(240)), payments.taken());
        assertEquals(BigDecimal.valueOf(260), payments.balances().get("maya@example.com"), "500 - 240");
    }

    @Test
    void a_declined_deposit_books_nothing() throws Exception {
        InMemoryReservationStore store = new InMemoryReservationStore();
        InMemoryPaymentService payments = new InMemoryPaymentService(InMemoryPaymentService.STARTING_BALANCES);
        MockMvc app = newApp(store, payments);

        // Ali has 100 EUR in his account; two nights cost 240.
        app.perform(post("/reservations").contentType(MediaType.APPLICATION_JSON)
                .content(MAYA.replace("\"guestName\":\"Maya\",\"guestEmail\":\"maya@example.com\"",
                    "\"guestName\":\"Ali\",\"guestEmail\":\"ali@example.com\"")))
            .andExpect(status().isPaymentRequired())
            .andExpect(jsonPath("$.title").value("DepositDeclined"));

        assertEquals(0, store.count(), "no booking was saved");
        assertEquals(BigDecimal.valueOf(100), payments.balances().get("ali@example.com"), "and no money was taken");
    }
}
