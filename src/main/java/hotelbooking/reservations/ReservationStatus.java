package hotelbooking.reservations;

// «enumeration» from the class diagram: a reservation is Confirmed or Cancelled, nothing else.
public enum ReservationStatus {
    CONFIRMED("Confirmed"),
    CANCELLED("Cancelled"),
    // P12c: held while the saga is still taking the deposit and asking the front desk. Not booked yet, but
    // the room is held: nobody else can book those nights until it is Confirmed or Cancelled. Added at the
    // end, so the statuses that were already there keep their places.
    PENDING("Pending");

    private final String text;

    ReservationStatus(String text) {
        this.text = text;
    }

    // The status as the reservations table and the API write it.
    public String text() {
        return text;
    }

    // The status a reservations row holds. Anything else is not a status this app writes.
    public static ReservationStatus fromText(String text) {
        for (ReservationStatus status : values()) {
            if (status.text.equals(text)) return status;
        }
        throw new IllegalArgumentException("Unknown reservation status: " + text);
    }
}
