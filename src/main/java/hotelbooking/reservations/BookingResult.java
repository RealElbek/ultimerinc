package hotelbooking.reservations;

// What reserve() answers: an outcome (Accepted / Unavailable / InvalidDates),
// the id when something was saved, and (new for R6) whether the confirmation failed.
// Held with the new reservation's id, or why not: InvalidDates or Unavailable.
public record BookingResult(String outcome, String reservationId) {
    public BookingResult(String outcome) {
        this(outcome, null);
    }

    // Prints "Accepted R101" or just "Unavailable", exactly like P03.
    @Override
    public String toString() {
        return reservationId == null ? outcome : outcome + " " + reservationId;
    }
}
