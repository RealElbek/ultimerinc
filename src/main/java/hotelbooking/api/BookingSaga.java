package hotelbooking.api;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import hotelbooking.payments.CardCompany;
import hotelbooking.payments.ChargeStatus;
import hotelbooking.payments.RefundStatus;
import hotelbooking.reservations.BookingResult;
import hotelbooking.reservations.BookingService;
import hotelbooking.reservations.DateRange;
import hotelbooking.reservations.Guest;
import hotelbooking.reservations.IdempotencyStore;
import hotelbooking.reservations.KeyClaim;
import hotelbooking.rooms.Room;

// P12c Steps 3 and 4: the booking as a saga, run by an orchestrator inside the app.
//
// The card company will not hold a transaction open for the hotel, so a booking is three local
// transactions, each committed at once: hold the room, take the deposit, confirm. When a later step is
// refused, the earlier ones are made amends for - the room is let go, the deposit refunded.
//
// How far each booking got is a row in saga_runs, written in the same hotel transaction as the step's own
// change. A restarted app reads those rows and carries every unfinished booking on from where it was.
public class BookingSaga {
    // The states a booking that goes well passes through, in order - room_reserved, charged, done - and the
    // ones a booking that was not made ends in. compensating, compensated and stuck describe only the money:
    // the room was let go in the transaction that decided "not booked".
    public enum State {
        ROOM_RESERVED("room_reserved"),
        CHARGED("charged"),
        DONE("done"),
        COMPENSATING("compensating"),
        COMPENSATED("compensated"),
        STUCK("stuck");

        private final String text;

        State(String text) {
            this.text = text;
        }

        // The state as saga_runs writes it.
        public String text() {
            return text;
        }

        public static State fromText(String text) {
            for (State state : values()) {
                if (state.text.equals(text)) return state;
            }
            throw new IllegalArgumentException("Unknown saga state: " + text);
        }

        // Somebody still has to drive a run in this state on: recovery does, at the next start.
        public boolean unfinished() {
            return this == ROOM_RESERVED || this == CHARGED || this == COMPENSATING;
        }
    }

    // What the guest is told - written down with the decision, so a repeat is told the same.
    public enum Outcome {
        BOOKED("Booked"),
        DEPOSIT_DECLINED("DepositDeclined"),
        // A charge and its refund are not P12b's Unavailable or NotBooked, which promised "nothing was taken":
        // they get titles of their own, and the old titles keep their meaning.
        ROOM_WITHDRAWN("RoomWithdrawn"),
        DEPOSIT_UNCONFIRMED("DepositUnconfirmed");

        private final String text;

        Outcome(String text) {
            this.text = text;
        }

        // The outcome as saga_runs writes it.
        public String text() {
            return text;
        }

        public static Outcome fromText(String text) {
            for (Outcome outcome : values()) {
                if (outcome.text.equals(text)) return outcome;
            }
            throw new IllegalArgumentException("Unknown saga outcome: " + text);
        }
    }

    // One row of saga_runs.
    public record SagaRun(String reservationId, State state, String guestEmail, BigDecimal amount, String chargeRequest,
                          String refundRequest, Outcome outcome, String note) {
        // Step 1's run: nothing decided yet, nothing owed back.
        public SagaRun(String reservationId, State state, String guestEmail, BigDecimal amount, String chargeRequest) {
            this(reservationId, state, guestEmail, amount, chargeRequest, null, null, null);
        }

        // The run as the next step leaves it: a changed copy, never a change in place.
        public SagaRun withState(State newState) {
            return new SagaRun(reservationId, newState, guestEmail, amount, chargeRequest, refundRequest, outcome, note);
        }

        public SagaRun withOutcome(Outcome newOutcome) {
            return new SagaRun(reservationId, state, guestEmail, amount, chargeRequest, refundRequest, newOutcome, note);
        }

        public SagaRun withRefundRequest(String newRefundRequest) {
            return new SagaRun(reservationId, state, guestEmail, amount, chargeRequest, newRefundRequest, outcome, note);
        }

        public SagaRun withNote(String newNote) {
            return new SagaRun(reservationId, state, guestEmail, amount, chargeRequest, refundRequest, outcome, newNote);
        }
    }

    // saga_runs, on one hotel transaction.
    public interface SagaLog {
        void start(SagaRun run);

        // Compare-and-set: writes run (its new state and fields) only if the row is still in fromState.
        // False means another driver moved it first, and this one must stop.
        boolean move(SagaRun run, State fromState);

        // null when there is no run for this reservation.
        SagaRun find(String reservationId);

        // Every run in room_reserved, charged or compensating, by reservation id.
        List<SagaRun> unfinished();
    }

    // What one hotel transaction can touch: the booking rule, the idempotency keys and saga_runs.
    public record HotelWork(BookingService service, IdempotencyStore keys, SagaLog runs) {}

    // Runs the work in one hotel transaction and commits when it returns; an exception rolls it all back.
    @FunctionalInterface
    public interface Hotel {
        void run(Consumer<HotelWork> work);
    }

    // Another driver moved this run first. Thrown inside the step's transaction, so it rolls back.
    public static class LostRace extends RuntimeException {
        public LostRace(String message) {
            super(message);
        }
    }

    // What a booking request is answered.
    //
    //   outcome     the saga decided: Booked, DepositDeclined, RoomWithdrawn or DepositUnconfirmed
    //   refused     InvalidDates or Unavailable, before anything was written
    //   inProgress  a repeat of a booking that is still being made, or a driver that lost a race
    //   keyReused   the Idempotency-Key belongs to a different request
    public record SagaAnswer(String reservationId, Outcome outcome, String refused, boolean inProgress, boolean keyReused) {
        static SagaAnswer decided(String reservationId, Outcome outcome) {
            return new SagaAnswer(reservationId, outcome, null, false, false);
        }

        static SagaAnswer refusedAs(String refused) {
            return new SagaAnswer(null, null, refused, false, false);
        }

        static SagaAnswer stillInProgress(String reservationId) {
            return new SagaAnswer(reservationId, null, null, true, false);
        }

        static SagaAnswer reusedKey() {
            return new SagaAnswer(null, null, null, false, true);
        }

        // The demo's words, as P12 printed them: "Accepted R101", "Unavailable", "InvalidDates".
        @Override
        public String toString() {
            if (outcome == Outcome.BOOKED) return "Accepted " + reservationId;
            if (outcome != null) return outcome.text();
            if (refused != null) return refused;
            return inProgress ? "BookingInProgress" : "IdempotencyKeyReused";
        }
    }

    // What recovery did with one run: the state it was found in, and the state it ended in.
    public record Resumed(String reservationId, State found, State ended) {}

    private final Hotel hotel;
    private final CardCompany card;
    private final Consumer<String> afterCharge;
    private final Runnable roomsChanged;

    public BookingSaga(Hotel hotel, CardCompany card) {
        this(hotel, card, chargeRequest -> { }, () -> { });
    }

    public BookingSaga(Hotel hotel, CardCompany card, Consumer<String> afterCharge) {
        this(hotel, card, afterCharge, () -> { });
    }

    // afterCharge is where Step 4's crash switch stops the app; roomsChanged is called after every committed
    // step that held or let go of a room (the search cache).
    public BookingSaga(Hotel hotel, CardCompany card, Consumer<String> afterCharge, Runnable roomsChanged) {
        this.hotel = hotel;
        this.card = card;
        this.afterCharge = afterCharge;
        this.roomsChanged = roomsChanged;
    }

    public SagaAnswer book(Guest guest, Room room, DateRange stay) {
        return book(guest, room, stay, null, "");
    }

    public SagaAnswer book(Guest guest, Room room, DateRange stay, String key, String requestHash) {
        Object started = inHotel(work -> hold(work, guest, room, stay, key, requestHash));
        if (started instanceof SagaAnswer answer) return answer;
        SagaRun run = (SagaRun) started;
        roomsChanged.run();
        drive(run);
        return inHotel(work -> answer(work.runs().find(run.reservationId()), run.reservationId()));
    }

    // At start, before the app takes requests: every unfinished run, driven on from its state.
    public List<Resumed> resumeUnfinished() {
        List<Resumed> resumed = new ArrayList<>();
        for (SagaRun run : inHotel(work -> work.runs().unfinished())) {
            drive(run);
            SagaRun after = inHotel(work -> work.runs().find(run.reservationId()));
            resumed.add(new Resumed(run.reservationId(), run.state(), after.state()));
        }
        return resumed;
    }

    // ---------------------------------------------------------------- step 1, in the request's transaction

    // Hands back the run to drive on (a SagaRun) - or, when there is nothing to drive, the answer itself
    // (a SagaAnswer).
    private static Object hold(HotelWork work, Guest guest, Room room, DateRange stay, String key, String requestHash) {
        if (key != null) {
            KeyClaim claim = work.keys().claim(key, requestHash);
            if (!claim.claimed()) {
                if (!claim.storedHash().equals(requestHash)) return SagaAnswer.reusedKey();
                String stored = claim.storedReservationId();
                return answer(stored == null ? null : work.runs().find(stored), stored);
            }
        }
        BookingResult held = work.service().hold(guest, room, stay);
        if (held.reservationId() == null) {
            if (key != null) work.keys().release(key); // refused before anything was written: a later attempt may try again
            return SagaAnswer.refusedAs(held.outcome());
        }
        // The reservation (Pending), its run and its key: one transaction, because they share a database.
        BigDecimal amount = BookingService.DEPOSIT_PER_NIGHT.multiply(BigDecimal.valueOf(stay.nights()));
        SagaRun run = new SagaRun(held.reservationId(), State.ROOM_RESERVED, guest.email(), amount, "c-" + held.reservationId());
        work.runs().start(run);
        if (key != null) work.keys().complete(key, held.reservationId());
        return run;
    }

    // ---------------------------------------------------------------- steps 2 to 4

    private void drive(SagaRun run) {
        // Each step hands on the run as it now stands, so the next step writes what this one decided.
        try {
            SagaRun current = run;
            if (current.state() == State.ROOM_RESERVED) current = charge(current);
            if (current.state() == State.CHARGED) current = confirm(current);
            if (current.state() == State.COMPENSATING) refund(current);
        } catch (LostRace lost) {
            // Another driver has this run; its decision is in saga_runs for the answer.
        }
    }

    private SagaRun charge(SagaRun run) {
        // The request id was made once, in step 1, and is sent unchanged on every attempt: the card company
        // answers a charge it has already made from its own record, and takes nothing twice.
        ChargeStatus charged = card.charge(run.chargeRequest(), run.reservationId(), run.guestEmail(), run.amount());
        if (charged == ChargeStatus.CHARGED) {
            afterCharge.accept(run.chargeRequest());
            SagaRun moved = run.withState(State.CHARGED);
            hotel.run(work -> move(work, moved, State.ROOM_RESERVED));
            return moved;
        }
        if (charged == ChargeStatus.DECLINED) {
            // Nothing was taken, so nothing is owed: straight to compensated.
            return notBooked(run.withState(State.COMPENSATED).withOutcome(Outcome.DEPOSIT_DECLINED), State.ROOM_RESERVED);
        }
        // Unavailable: nobody knows whether the money moved. The amends assume it did - a refund of a charge
        // the card company never made voids it instead.
        return notBooked(run.withState(State.COMPENSATING).withOutcome(Outcome.DEPOSIT_UNCONFIRMED)
            .withRefundRequest("r-" + run.reservationId()), State.ROOM_RESERVED);
    }

    private SagaRun confirm(SagaRun run) {
        SagaRun decided = inHotel(work -> confirmOrLetGo(work, run));
        roomsChanged.run();
        return decided;
    }

    private static SagaRun confirmOrLetGo(HotelWork work, SagaRun run) {
        if (work.service().canConfirm(run.reservationId())) {
            SagaRun booked = run.withState(State.DONE).withOutcome(Outcome.BOOKED);
            move(work, booked, State.CHARGED);              // the first write of the step
            work.service().confirm(run.reservationId());    // Confirmed, and the outbox row
            return booked;
        }
        // The front desk says no: the room went out of service while the deposit was being taken.
        SagaRun refused = run.withState(State.COMPENSATING).withOutcome(Outcome.ROOM_WITHDRAWN)
            .withRefundRequest("r-" + run.reservationId());
        decideNotBooked(work, refused, State.CHARGED);
        return refused;
    }

    private void refund(SagaRun run) {
        String refundRequest = run.refundRequest() != null ? run.refundRequest() : "r-" + run.reservationId();
        RefundStatus refunded = card.refund(refundRequest, run.chargeRequest(), run.reservationId(), run.guestEmail(),
            run.amount());
        if (refunded == RefundStatus.REFUNDED) {
            hotel.run(work -> move(work, run.withState(State.COMPENSATED), State.COMPENSATING));
        } else if (refunded == RefundStatus.REFUSED) {
            // Retrying will not help: the card is closed. Written down, so a person finds it.
            String note = "refund " + refundRequest + " refused: the card is closed";
            hotel.run(work -> move(work, run.withState(State.STUCK).withNote(note), State.COMPENSATING));
        }
        // Unavailable: the run stays compensating, and the next start tries the refund again.
    }

    private SagaRun notBooked(SagaRun decided, State fromState) {
        hotel.run(work -> decideNotBooked(work, decided, fromState));
        roomsChanged.run();
        return decided;
    }

    // The work's answer, from one hotel transaction: hotel runs it, and the answer is kept on the way out.
    private <T> T inHotel(Function<HotelWork, T> work) {
        AtomicReference<T> answer = new AtomicReference<>();
        hotel.run(step -> answer.set(work.apply(step)));
        return answer.get();
    }

    // The compare-and-set, always a step's first write: if another driver got there first, the whole
    // transaction rolls back and this driver stops.
    static void move(HotelWork work, SagaRun run, State fromState) {
        if (!work.runs().move(run, fromState)) {
            throw new LostRace(run.reservationId() + " is no longer " + fromState.text());
        }
    }

    // The decision "not booked", in one transaction: the run's new state, the room let go, the key freed.
    // The room does not wait for the refund - that is the card company's business, and may take a while.
    static void decideNotBooked(HotelWork work, SagaRun decided, State fromState) {
        move(work, decided, fromState);
        work.service().release(decided.reservationId());
        work.keys().releaseFor(decided.reservationId());
    }

    // What a request - or a repeat with the same key - is told about one run.
    static SagaAnswer answer(SagaRun run, String reservationId) {
        if (run == null) return SagaAnswer.decided(reservationId, Outcome.BOOKED); // a key from before the saga: P11's answer
        if (run.outcome() == null) return SagaAnswer.stillInProgress(reservationId);
        return SagaAnswer.decided(reservationId, run.outcome());
    }
}
