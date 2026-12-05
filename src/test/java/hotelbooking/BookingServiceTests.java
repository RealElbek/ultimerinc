package hotelbooking;

// Tests for the booking service after the P06 move into modules.
//
// P12c: a booking is a saga now (hold, take the deposit, confirm), so these tests book through the same
// saga the app runs, with everything in memory.
// Run them from the hotel-booking folder:  mvn -q test
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import hotelbooking.api.BookingSaga;
import hotelbooking.api.BookingSaga.HotelWork;
import hotelbooking.api.InMemorySagaLog;
import hotelbooking.notifications.Confirmation;
import hotelbooking.notifications.NotificationSender;
import hotelbooking.notifications.internal.SmsNotificationSender;
import hotelbooking.payments.internal.InMemoryCardCompany;
import hotelbooking.reservations.BookingService;
import hotelbooking.reservations.DateRange;
import hotelbooking.reservations.Guest;
import hotelbooking.reservations.internal.InMemoryIdempotencyStore;
import hotelbooking.reservations.internal.InMemoryReservationStore;
import hotelbooking.rooms.Room;
import hotelbooking.rooms.internal.InMemoryFrontDesk;
import org.junit.jupiter.api.Test;

// A stand-in sender for tests: remembers what it would send, or fails on purpose.
class FakeNotificationSender implements NotificationSender {
    private final boolean fail;
    final List<String> sent = new ArrayList<>();

    FakeNotificationSender(boolean fail) {
        this.fail = fail;
    }

    @Override
    public void sendConfirmation(Confirmation confirmation) {
        if (fail) throw new IllegalStateException("The mail server is down.");
        sent.add(confirmation.reservationId());
    }
}

class BookingServiceTests {
    static final Room R7 = new Room("R7", "Standard");
    static final Room R8 = new Room("R8", "Deluxe");
    static final Guest MAYA = new Guest("Maya", "maya@example.com");
    static final Guest OMAR = new Guest("Omar", "omar@example.com");
    static final Guest NORA = new Guest("Nora", "nora@example.com");

    static DateRange nov(int checkIn, int checkOut) {
        return new DateRange(LocalDate.of(2026, 11, checkIn), LocalDate.of(2026, 11, checkOut));
    }

    static BookingSaga sagaFor(BookingService service) {
        InMemoryIdempotencyStore keys = new InMemoryIdempotencyStore();
        InMemorySagaLog runs = new InMemorySagaLog();
        return new BookingSaga(work -> work.accept(new HotelWork(service, keys, runs)),
            new InMemoryCardCompany(InMemoryCardCompany.STARTING_BALANCES));
    }

    // The only place that builds the service: after the refactoring it takes any sender.
    record Fixture(BookingSaga saga, BookingService service, InMemoryReservationStore store, FakeNotificationSender sender) {}

    static Fixture newService(boolean failingSender) {
        InMemoryReservationStore store = new InMemoryReservationStore();
        FakeNotificationSender sender = new FakeNotificationSender(failingSender);
        BookingService service = new BookingService(List.of(R7, R8), store, new InMemoryFrontDesk(), sender);
        return new Fixture(sagaFor(service), service, store, sender);
    }

    @Test
    void maya_gets_R7_when_it_is_free() {
        Fixture fixture = newService(false);
        assertEquals("Accepted R101", fixture.saga().book(MAYA, R7, nov(12, 14)).toString());
    }

    @Test
    void omar_is_refused_when_a_night_is_shared() {
        Fixture fixture = newService(false);
        fixture.saga().book(MAYA, R7, nov(12, 14));
        assertEquals("Unavailable", fixture.saga().book(OMAR, R7, nov(13, 15)).toString());
        assertEquals(1, fixture.store().count());
    }

    @Test
    void nora_can_arrive_on_the_day_maya_leaves() {
        Fixture fixture = newService(false);
        fixture.saga().book(MAYA, R7, nov(12, 14));
        assertEquals("Accepted R102", fixture.saga().book(NORA, R7, nov(14, 16)).toString());
    }

    @Test
    void check_out_must_be_after_check_in() {
        Fixture fixture = newService(false);
        assertEquals("InvalidDates", fixture.saga().book(OMAR, R8, nov(15, 15)).toString());
        assertEquals(0, fixture.store().count());
    }

    @Test
    void cancelling_frees_the_room_again() {
        Fixture fixture = newService(false);
        fixture.saga().book(MAYA, R7, nov(12, 14));
        assertTrue(fixture.service().cancel("R101"));
        assertTrue(fixture.service().findFreeRooms(nov(12, 14)).contains(R7));
    }

    @Test
    void one_confirmation_per_accepted_booking() {
        Fixture fixture = newService(false);
        fixture.saga().book(MAYA, R7, nov(12, 14));
        fixture.saga().book(OMAR, R7, nov(13, 15));
        fixture.saga().book(NORA, R7, nov(14, 16));
        assertEquals(List.of("R101", "R102"), fixture.sender().sent);
    }

    @Test
    void a_confirmation_that_cannot_be_written_fails_the_confirm_step() {
        // P12c: the confirmation is part of the confirm step's transaction, so its failure is that step's
        // failure. In PostgreSQL the step rolls back and the run waits for the next start.
        Fixture fixture = newService(true);
        fixture.service().hold(MAYA, R7, nov(12, 14));
        assertThrows(IllegalStateException.class, () -> fixture.service().confirm("R101"));
    }

    @Test
    void sms_confirmations_need_no_change_to_BookingService() {
        SmsNotificationSender sms = new SmsNotificationSender();
        BookingService service = new BookingService(List.of(R7, R8), new InMemoryReservationStore(), new InMemoryFrontDesk(), sms);
        sagaFor(service).book(MAYA, R7, nov(12, 14));
        assertEquals(1, sms.sent());
    }

    // ---- My extra tests (edge cases the course does not test) ----

    @Test
    void cancelling_twice_or_an_unknown_id_is_refused() {
        Fixture fixture = newService(false);
        fixture.saga().book(MAYA, R7, nov(12, 14));
        assertTrue(fixture.service().cancel("R101"));
        org.junit.jupiter.api.Assertions.assertFalse(fixture.service().cancel("R101"));
        org.junit.jupiter.api.Assertions.assertFalse(fixture.service().cancel("R999"));
    }

    @Test
    void view_shows_a_booking_and_keeps_it_after_cancel() { // R5
        Fixture fixture = newService(false);
        fixture.saga().book(MAYA, R7, nov(12, 14));
        assertEquals("Maya, R7, 12-14 Nov, Confirmed", fixture.service().view("R101"));
        fixture.service().cancel("R101");
        assertEquals("Maya, R7, 12-14 Nov, Cancelled", fixture.service().view("R101"));
        assertEquals("NotFound", fixture.service().view("R999"));
    }
}
