package hotelbooking;

// P12c Steps 3 and 4: the booking saga, with the card company, the front desk and saga_runs in memory - so
// every path, including a crash between two steps, can be run without Docker.
// Run them with the other tests from the hotel-booking folder:  mvn -q test
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import hotelbooking.api.BookingSaga;
import hotelbooking.api.BookingSaga.HotelWork;
import hotelbooking.api.BookingSaga.Outcome;
import hotelbooking.api.BookingSaga.Resumed;
import hotelbooking.api.BookingSaga.SagaAnswer;
import hotelbooking.api.BookingSaga.State;
import hotelbooking.api.InMemorySagaLog;
import hotelbooking.notifications.Confirmation;
import hotelbooking.notifications.NotificationSender;
import hotelbooking.payments.internal.InMemoryCardCompany;
import hotelbooking.payments.internal.InMemoryCardCompany.Decision;
import hotelbooking.reservations.BookingService;
import hotelbooking.reservations.DateRange;
import hotelbooking.reservations.Guest;
import hotelbooking.reservations.ReservationStatus;
import hotelbooking.reservations.internal.InMemoryIdempotencyStore;
import hotelbooking.reservations.internal.InMemoryReservationStore;
import hotelbooking.rooms.Room;
import hotelbooking.rooms.internal.InMemoryFrontDesk;
import org.junit.jupiter.api.Test;

class SagaTests {
    static final Room R8 = new Room("R8", "Deluxe");
    static final Guest NORA = new Guest("Nora", "nora@example.com");
    static final Guest ALI = new Guest("Ali", "ali@example.com");
    static final DateRange STAY = new DateRange(LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 22)); // two nights: a deposit of 240

    static class CountingSender implements NotificationSender {
        final List<String> sent = new ArrayList<>();

        @Override
        public void sendConfirmation(Confirmation confirmation) {
            sent.add(confirmation.reservationId());
        }
    }

    // Stands in for the app dying: nothing after it runs.
    static class Crash extends RuntimeException {
        Crash(String chargeRequest) {
            super(chargeRequest);
        }
    }

    // One hotel - store, keys, saga_runs, front desk, card company - shared by every saga built on it.
    static class InMemoryHotel {
        final InMemoryReservationStore store = new InMemoryReservationStore();
        final InMemoryIdempotencyStore keys = new InMemoryIdempotencyStore();
        final InMemorySagaLog runs = new InMemorySagaLog();
        final InMemoryFrontDesk desk = new InMemoryFrontDesk();
        final InMemoryCardCompany card = new InMemoryCardCompany(InMemoryCardCompany.STARTING_BALANCES);
        final CountingSender sender = new CountingSender();

        BookingSaga saga() {
            return saga(chargeRequest -> { });
        }

        BookingSaga saga(Consumer<String> afterCharge) {
            BookingService service = new BookingService(List.of(R8), store, desk, sender);
            return new BookingSaga(work -> work.accept(new HotelWork(service, keys, runs)), card, afterCharge);
        }

        State state() {
            return runs.find("R101").state();
        }
    }

    @Test
    void a_booking_that_goes_well_ends_done_with_one_charge() {
        InMemoryHotel hotel = new InMemoryHotel();

        SagaAnswer answer = hotel.saga().book(NORA, R8, STAY);

        assertEquals(Outcome.BOOKED, answer.outcome());
        assertEquals(State.DONE, hotel.state());
        assertEquals(ReservationStatus.CONFIRMED, hotel.store.find("R101").status());
        assertEquals(Map.of("c-R101", new Decision("charge", BigDecimal.valueOf(240))), hotel.card.charges());
        assertEquals(List.of("R101"), hotel.sender.sent);
    }

    @Test
    void a_declined_deposit_lets_the_room_go_and_frees_the_key() {
        InMemoryHotel hotel = new InMemoryHotel();

        SagaAnswer answer = hotel.saga().book(ALI, R8, STAY, "k-ali", "ali");

        assertEquals(Outcome.DEPOSIT_DECLINED, answer.outcome());
        assertEquals(State.COMPENSATED, hotel.state());
        assertEquals(ReservationStatus.CANCELLED, hotel.store.find("R101").status());
        assertTrue(hotel.keys.claim("k-ali", "ali").claimed(), "a later attempt with the key books afresh");
    }

    @Test
    void a_room_that_goes_out_of_service_is_refunded_and_let_go() {
        InMemoryHotel hotel = new InMemoryHotel();

        // Between the charge and the confirm, the front desk takes R8 out of service.
        SagaAnswer answer = hotel.saga(chargeRequest -> hotel.desk.takeOutOfService("R8")).book(NORA, R8, STAY);

        assertEquals(Outcome.ROOM_WITHDRAWN, answer.outcome());
        assertEquals(State.COMPENSATED, hotel.state());
        assertEquals(ReservationStatus.CANCELLED, hotel.store.find("R101").status());
        assertEquals(List.of("charge c-R101", "refund r-R101"), hotel.card.calls());
        assertEquals(BigDecimal.valueOf(500), hotel.card.balances().get("nora@example.com"), "charged, then given back");
    }

    @Test
    void a_refund_the_card_refuses_leaves_the_run_stuck_for_a_person() {
        InMemoryHotel hotel = new InMemoryHotel();

        SagaAnswer answer = hotel.saga(chargeRequest -> {
            hotel.desk.takeOutOfService("R8");
            hotel.card.close("nora@example.com");
        }).book(NORA, R8, STAY);

        assertEquals(Outcome.ROOM_WITHDRAWN, answer.outcome(), "the guest is told what was decided");
        assertEquals(State.STUCK, hotel.state());
        assertEquals("refund r-R101 refused: the card is closed", hotel.runs.find("R101").note());
        assertEquals(ReservationStatus.CANCELLED, hotel.store.find("R101").status(), "the room does not wait for the money");
        assertEquals(BigDecimal.valueOf(260), hotel.card.balances().get("nora@example.com"), "the 240 is still owed");
    }

    @Test
    void a_run_resumed_after_a_crash_charges_the_card_once() {
        InMemoryHotel hotel = new InMemoryHotel();

        // Charged, then the app dies.
        assertThrows(Crash.class, () -> hotel.saga(chargeRequest -> {
            throw new Crash(chargeRequest);
        }).book(NORA, R8, STAY));
        assertEquals(State.ROOM_RESERVED, hotel.state(), "the run never heard about the charge");

        List<Resumed> resumed = hotel.saga().resumeUnfinished(); // the restarted app

        assertEquals(List.of(new Resumed("R101", State.ROOM_RESERVED, State.DONE)), resumed);
        assertEquals(List.of("charge c-R101", "charge c-R101"), hotel.card.calls(), "the same request id, sent again");
        assertEquals(Map.of("c-R101", new Decision("charge", BigDecimal.valueOf(240))), hotel.card.charges(), "and taken once");
    }
}
