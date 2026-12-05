package hotelbooking;

import java.util.ArrayList;
import java.util.List;

// Keeps reservations in a list in memory (lost when the program stops).
// It is the P03 ReservationStore, renamed, now implementing the interface.
public class InMemoryReservationStore implements ReservationStore {
    private final List<Reservation> rows = new ArrayList<>();

    @Override
    public int count() {
        return rows.size();
    }

    // Asks every reservation "do you block this room on these nights?"
    @Override
    public boolean hasOverlap(Room room, DateRange stay) {
        return rows.stream().anyMatch(row -> row.blocks(room, stay));
    }

    @Override
    public void save(Reservation reservation) {
        rows.add(reservation);
    }

    @Override
    public Reservation find(String id) {
        return rows.stream().filter(row -> row.id().equals(id)).findFirst().orElse(null);
    }

    // Used by the race demo to show how many Confirmed bookings one room got.
    @Override
    public int countConfirmed(Room room, DateRange stay) {
        return (int) rows.stream().filter(row -> row.blocks(room, stay)).count();
    }
}
