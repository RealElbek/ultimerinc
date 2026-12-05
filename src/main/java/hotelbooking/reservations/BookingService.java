package hotelbooking.reservations;

import java.math.BigDecimal;
import java.util.List;
import hotelbooking.notifications.Confirmation;
import hotelbooking.notifications.NotificationSender;
import hotelbooking.payments.PaymentService;
import hotelbooking.payments.PaymentStatus;
import hotelbooking.rooms.Room;

// Owns the booking rule. Uses only the public contracts of Rooms, Payments and Notifications.
public class BookingService {
    // P12b: what a booking takes from the guest's account, per night, in euros. The deposit is not given
    // back when a guest cancels: that is the hotel's rule (docs/adr-007-two-phase-commit.md).
    public static final BigDecimal DEPOSIT_PER_NIGHT = BigDecimal.valueOf(120);

    private final List<Room> rooms;
    private final ReservationStore store;
    private final PaymentService payments;
    private final NotificationSender notifications;
    private final int slowStepMs;

    public BookingService(List<Room> rooms, ReservationStore store, PaymentService payments, NotificationSender notifications) {
        this(rooms, store, payments, notifications, 0);
    }

    public BookingService(List<Room> rooms, ReservationStore store, PaymentService payments, NotificationSender notifications,
                          int slowStepMs) {
        this.rooms = rooms;
        this.store = store;
        this.payments = payments;
        this.notifications = notifications;
        this.slowStepMs = slowStepMs;
    }

    public List<Room> findFreeRooms(DateRange stay) {
        return rooms.stream().filter(room -> !store.hasOverlap(room, stay)).toList();
    }

    public BookingResult reserve(Guest guest, Room room, DateRange stay) {
        if (!stay.isValid()) return new BookingResult("InvalidDates");
        if (store.hasOverlap(room, stay)) return new BookingResult("Unavailable");

        pause(); // does nothing normally; the race demo makes this step slow

        Reservation reservation = new Reservation(store.nextReservationId(), guest, room, stay);
        // P12b: the deposit comes before the save, so a guest who cannot pay leaves nothing behind -
        // in a list in memory as well as in PostgreSQL. In PostgreSQL the two writes are in two
        // databases, and the unit of work in Main commits them both or neither.
        PaymentStatus paid = payments.takeDeposit(reservation.id(), guest.email(),
                DEPOSIT_PER_NIGHT.multiply(BigDecimal.valueOf(stay.nights())));
        if (paid == PaymentStatus.DECLINED) return new BookingResult("DepositDeclined");
        if (paid == PaymentStatus.UNAVAILABLE) return new BookingResult("PaymentsUnavailable");
        try {
            store.save(reservation);
        } catch (OverlapRejectedException rejected) {
            // Another request saved an overlapping reservation after our check and before our save.
            // The check was honest when it ran; it had simply stopped being true. The guest gets the
            // same answer either way.
            return new BookingResult("Unavailable");
        }
        try {
            // Notifications gets its own message: the five fields it needs, not the Reservation.
            notifications.sendConfirmation(new Confirmation(reservation.id(), guest.email(), room.number(), stay.checkIn(), stay.checkOut()));
        } catch (RuntimeException failure) {
            // R6: the booking is already saved, so a failed message must not undo or hide it.
            return new BookingResult("Accepted", reservation.id(), true);
        }
        return new BookingResult("Accepted", reservation.id());
    }

    public boolean cancel(String reservationId) {
        Reservation reservation = store.find(reservationId);
        return reservation != null && reservation.cancel();
    }

    // P12: one reservation, as whichever database this service was given has it.
    public Reservation findReservation(String reservationId) {
        return store.find(reservationId);
    }

    // My improvement (since P03, R5 View): the course code still has no "view a booking" method.
    public String view(String reservationId) {
        Reservation reservation = store.find(reservationId);
        return reservation == null ? "NotFound" : reservation.describe();
    }

    private void pause() {
        try {
            Thread.sleep(slowStepMs);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
