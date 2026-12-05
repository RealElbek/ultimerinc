package hotelbooking.reservations.internal;

import java.util.ArrayList;
import java.util.List;
import hotelbooking.reservations.DateRange;
import hotelbooking.reservations.OverlapRejectedException;
import hotelbooking.reservations.Reservation;
import hotelbooking.reservations.ReservationStore;
import hotelbooking.rooms.Room;

// Keeps reservations in a list. P07 adds a PostgreSQL store with the same interface.
public class InMemoryReservationStore implements ReservationStore {
    private final List<Reservation> rows = new ArrayList<>();

    // Spring Boot answers several requests at once on different threads, and this list is the whole
    // database here. Checking and adding inside one synchronized block is this store's version of
    // the exclusion constraint.
    private final Object gate = new Object();

    @Override
    public int count() {
        synchronized (gate) {
            return rows.size();
        }
    }

    @Override
    public boolean hasOverlap(Room room, DateRange stay) {
        synchronized (gate) {
            return rows.stream().anyMatch(row -> row.blocks(room, stay));
        }
    }

    // Safe here for the same reason save is: it holds the same lock.
    @Override
    public String nextReservationId() {
        synchronized (gate) {
            return "R" + (101 + rows.size());
        }
    }

    @Override
    public void save(Reservation reservation) {
        synchronized (gate) {
            if (rows.stream().anyMatch(row -> row.blocks(reservation.room(), reservation.stay()))) {
                throw new OverlapRejectedException(
                        reservation.room().number() + " already has a confirmed reservation for these nights.");
            }
            rows.add(reservation);
        }
    }

    @Override
    public Reservation find(String id) {
        synchronized (gate) {
            return rows.stream().filter(row -> row.id().equals(id)).findFirst().orElse(null);
        }
    }

    @Override
    public int countConfirmed(Room room, DateRange stay) {
        synchronized (gate) {
            return (int) rows.stream().filter(row -> row.blocks(room, stay)).count();
        }
    }
}
