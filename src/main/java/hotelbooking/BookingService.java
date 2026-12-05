package hotelbooking;

import java.util.List;

// Runs every request in order. After the P04 refactoring it depends ONLY on the two interfaces
// (ReservationStore, NotificationSender); Main decides which real classes to plug in.
// This is constructor injection: the dependencies come in through the constructor.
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

        Reservation reservation = new Reservation("R" + (101 + store.count()), guest, room, stay);
        store.save(reservation);
        try {
            notifications.sendConfirmation(reservation);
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

    private void pause() {
        if (slowStepMs <= 0) return; // my improvement: no sleep call at all in normal runs
        try {
            Thread.sleep(slowStepMs);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); // keep the interrupt flag for the caller
        }
    }
}
