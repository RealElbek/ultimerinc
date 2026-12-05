package hotelbooking.reservations;

import hotelbooking.rooms.Room;

// SOLID "D" (Dependency Inversion): BookingService depends on this promise, not on a list.
// Today the promise is kept by InMemoryReservationStore; from P07 by a PostgreSQL store.
public interface ReservationStore {
    int count();

    boolean hasOverlap(Room room, DateRange stay);

    void save(Reservation reservation);

    // Returns null when no reservation has that id.
    Reservation find(String id);

    int countConfirmed(Room room, DateRange stay);
}
