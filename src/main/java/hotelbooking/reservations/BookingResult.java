package hotelbooking.reservations;

// What reserve() answers: an outcome (Accepted / Unavailable / InvalidDates),
// the id when something was saved, and (new for R6) whether the confirmation failed.
public record BookingResult(String outcome, String reservationId, boolean notificationFailed) {
    public BookingResult(String outcome) {
        this(outcome, null, false);
    }

    public BookingResult(String outcome, String reservationId) {
        this(outcome, reservationId, false);
    }

    // Prints "Accepted R101" or just "Unavailable", exactly like P03.
    @Override
    public String toString() {
        return reservationId == null ? outcome : outcome + " " + reservationId;
    }
}
