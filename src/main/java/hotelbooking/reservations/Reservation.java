package hotelbooking.reservations;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import hotelbooking.rooms.Room;

public class Reservation {
    // The statuses that hold a room. Pending is the semantic lock: the database does not know what it
    // means, so every query that asks "is this room free?" has to count it.
    public static final Set<ReservationStatus> HOLDS_THE_ROOM = Set.of(ReservationStatus.PENDING, ReservationStatus.CONFIRMED);

    private final String id;
    private final Guest guest;
    private final Room room;
    private final DateRange stay;
    private ReservationStatus status;
    // P12c Step 5: what the guest asked for (null: nothing), and one counter per machine that changed it.
    private String specialRequest;
    private Map<String, Integer> version = Map.of();

    // P12c: a reservation is born Pending - the saga holds the room before it takes the deposit.
    public Reservation(String id, Guest guest, Room room, DateRange stay) {
        this(id, guest, room, stay, ReservationStatus.PENDING);
    }

    public Reservation(String id, Guest guest, Room room, DateRange stay, ReservationStatus status) {
        this.id = id;
        this.guest = guest;
        this.room = room;
        this.stay = stay;
        this.status = status;
    }

    public String id() {
        return id;
    }

    public Guest guest() {
        return guest;
    }

    public Room room() {
        return room;
    }

    public DateRange stay() {
        return stay;
    }

    public ReservationStatus status() {
        return status;
    }

    public String specialRequest() {
        return specialRequest;
    }

    // Sorted by machine name, so a version always reads the same way: {"A":1,"B":1}.
    public Map<String, Integer> version() {
        return version;
    }

    // P12c Step 5: the store sets the two together, when it reads them and when it writes them.
    public void setSpecialRequest(String text, Map<String, Integer> version) {
        this.specialRequest = text;
        this.version = Collections.unmodifiableMap(new TreeMap<>(version));
    }

    // A reservation blocks a request when it holds the same room and shares a night.
    public boolean blocks(Room room, DateRange stay) {
        return HOLDS_THE_ROOM.contains(status) && this.room.equals(room) && this.stay.overlaps(stay);
    }

    // P12c: the saga's last step. Only a held reservation can be confirmed.
    public boolean confirm() {
        if (status != ReservationStatus.PENDING) return false;
        status = ReservationStatus.CONFIRMED;
        return true;
    }

    // P12c: the saga decided "not booked", so the held room is let go.
    public boolean release() {
        if (status != ReservationStatus.PENDING) return false;
        status = ReservationStatus.CANCELLED;
        return true;
    }

    // The guest's own cancel: only a Confirmed reservation.
    public boolean cancel() {
        if (status != ReservationStatus.CONFIRMED) return false;
        status = ReservationStatus.CANCELLED;
        return true;
    }

    // My improvement (since P03, R5 View): "Maya, R7, 12-14 Nov, Confirmed"
    public String describe() {
        String statusText = status.text(); // P12c: Pending, Confirmed or Cancelled
        return guest.name() + ", " + room.number() + ", " + stay.shortText() + ", " + statusText;
    }
}
