package hotelbooking.reservations;

import hotelbooking.rooms.Room;

// One booking: links a guest, a room and a stay, and owns its status.
public class Reservation {
    private final String id;
    private final Guest guest;
    private final Room room;
    private final DateRange stay;
    // Every new reservation starts Confirmed; only cancel() can change it.
    private ReservationStatus status = ReservationStatus.CONFIRMED;

    public Reservation(String id, Guest guest, Room room, DateRange stay) {
        this.id = id;
        this.guest = guest;
        this.room = room;
        this.stay = stay;
    }

    public String id() {
        return id;
    }

    public Guest guest() {
        return guest;
    }

    // P07: the PostgreSQL store needs to read the room and the stay to write a row.
    public Room room() {
        return room;
    }

    public DateRange stay() {
        return stay;
    }

    public ReservationStatus status() {
        return status;
    }

    // A reservation blocks a request when it is still Confirmed for the same room and shares a night.
    public boolean blocks(Room room, DateRange stay) {
        return status == ReservationStatus.CONFIRMED && this.room.equals(room) && this.stay.overlaps(stay);
    }

    // R4: cancelling changes the status; nothing is deleted, so the history is kept.
    // Returns false when it was already cancelled.
    public boolean cancel() {
        if (status == ReservationStatus.CANCELLED) return false;
        status = ReservationStatus.CANCELLED;
        return true;
    }

    // My improvement (R5 View): "Maya, R7, 12-14 Nov, Confirmed"
    public String describe() {
        String statusText = status == ReservationStatus.CONFIRMED ? "Confirmed" : "Cancelled";
        return guest.name() + ", " + room.number() + ", " + stay.shortText() + ", " + statusText;
    }
}
