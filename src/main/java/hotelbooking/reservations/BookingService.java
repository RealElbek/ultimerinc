package hotelbooking.reservations;

import java.util.List;
import hotelbooking.notifications.Confirmation;
import hotelbooking.notifications.NotificationSender;
import hotelbooking.rooms.Room;

// Reservations module: owns the booking rule (P05 rule cards 1-3).
// Uses only the PUBLIC contracts of Rooms (Room) and Notifications (NotificationSender, Confirmation);
// ArchitectureTests fail if it ever imports another module's internal package.
// Dependencies still come in through the constructor (P04); Main decides which real classes to plug in.
public class BookingService {
    private final List<Room> rooms;
    private final ReservationStore store;
    private final NotificationSender notifications;
    private final int slowStepMs; // 0 normally; the race demo sets 500 ms

    public BookingService(List<Room> rooms, ReservationStore store, NotificationSender notifications) {
        this(rooms, store, notifications, 0);
    }

    public BookingService(List<Room> rooms, ReservationStore store, NotificationSender notifications, int slowStepMs) {
        this.rooms = rooms;
        this.store = store;
        this.notifications = notifications;
        this.slowStepMs = slowStepMs;
    }

    // R1 · Search: every room that no Confirmed booking blocks.
    public List<Room> findFreeRooms(DateRange stay) {
        return rooms.stream().filter(room -> !store.hasOverlap(room, stay)).toList();
    }

    // R2/R3 · Book: check dates -> check overlap -> save -> notify -> answer.
    public BookingResult reserve(Guest guest, Room room, DateRange stay) {
        if (!stay.isValid()) return new BookingResult("InvalidDates");
        if (store.hasOverlap(room, stay)) return new BookingResult("Unavailable");

        pause(); // does nothing normally; the race demo makes this step slow (check-then-act gap)

        Reservation reservation = new Reservation(store.nextReservationId(), guest, room, stay);
        try {
            store.save(reservation);
        } catch (OverlapRejectedException rejected) {
            // Another request saved an overlapping reservation after our check and before our save.
            // The check was honest when it ran; it had simply stopped being true. The guest gets the
            // same answer either way.
            return new BookingResult("Unavailable");
        }
        try {
            // P06: Notifications gets its own message - the five fields it needs, not the Reservation.
            notifications.sendConfirmation(new Confirmation(
                    reservation.id(), guest.email(), room.number(), stay.checkIn(), stay.checkOut()));
        } catch (RuntimeException failure) {
            // R6: the booking is already saved, so a failed message must not undo or hide it.
            return new BookingResult("Accepted", reservation.id(), true);
        }
        return new BookingResult("Accepted", reservation.id());
    }

    // R4 · Cancel: false when the id is unknown or already cancelled.
    public boolean cancel(String reservationId) {
        Reservation reservation = store.find(reservationId);
        return reservation != null && reservation.cancel();
    }

    // My improvement (R5 · View): kept from P03 - the course code still has no View method.
    public String view(String reservationId) {
        Reservation reservation = store.find(reservationId);
        return reservation == null ? "NotFound" : reservation.describe();
    }

    // P12: one reservation, as whichever database this service was given has it.
    public Reservation findReservation(String reservationId) {
        return store.find(reservationId);
    }

    private void pause() {
        if (slowStepMs <= 0) return; // my improvement: no sleep call at all in normal runs
        try {
            Thread.sleep(slowStepMs);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); // keep the interrupt flag for the caller
        }
    }
}
