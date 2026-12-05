package hotelbooking.reservations.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import hotelbooking.reservations.DateRange;
import hotelbooking.reservations.OverlapRejectedException;
import hotelbooking.reservations.Reservation;
import hotelbooking.reservations.ReservationStatus;
import hotelbooking.reservations.ReservationStore;
import hotelbooking.reservations.SpecialRequestState;
import hotelbooking.rooms.Room;

// Keeps reservations in a list. P07 adds a PostgreSQL store with the same interface.
public class InMemoryReservationStore implements ReservationStore {
    // P12c Step 5: one clash kept for the front desk - the stored request and the other one, each with its version.
    public record Clash(String reservationId, String keptText, Map<String, Integer> keptVersion, String otherText,
                        Map<String, Integer> otherVersion) {}

    private final List<Reservation> rows = new ArrayList<>();
    private final List<Clash> clashes = new ArrayList<>();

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

    // The list holds the objects themselves, so asked twice it hands back the same one.
    @Override
    public Reservation find(String id) {
        synchronized (gate) {
            return rows.stream().filter(row -> row.id().equals(id)).findFirst().orElse(null);
        }
    }

    @Override
    public int countConfirmed(Room room, DateRange stay) {
        synchronized (gate) {
            return (int) rows.stream()
                .filter(row -> row.status() == ReservationStatus.CONFIRMED && row.blocks(room, stay))
                .count();
        }
    }

    @Override
    public SpecialRequestState lockSpecialRequest(String id) {
        Reservation row = find(id);
        return row == null ? null : new SpecialRequestState(row.status(), row.specialRequest(), row.version());
    }

    @Override
    public void writeSpecialRequest(String id, String text, Map<String, Integer> version) {
        find(id).setSpecialRequest(text, version);
    }

    @Override
    public void keepClash(String id, SpecialRequestState kept, String otherText, Map<String, Integer> otherVersion) {
        Clash clash = new Clash(id, kept.text(), kept.version(), otherText, otherVersion);
        synchronized (gate) {
            if (!clashes.contains(clash)) clashes.add(clash); // the same tablet edit sent twice is one clash
        }
    }

    // P12c Step 5: the clashes kept, oldest first.
    public List<Clash> clashes() {
        synchronized (gate) {
            return List.copyOf(clashes);
        }
    }
}
