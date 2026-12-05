package hotelbooking.reservations;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.format.TextStyle;
import java.util.Locale;

// The stay: check-in day included, check-out day excluded (half-open range [checkIn, checkOut)).
// A value object: it only holds two dates and answers questions about them.
public record DateRange(LocalDate checkIn, LocalDate checkOut) {

    // R3: a stay must be at least one night long.
    public boolean isValid() {
        return checkOut.isAfter(checkIn);
    }

    // P12b: the deposit is charged per night. 12-14 Nov is two nights: the 12th and the 13th.
    public int nights() {
        return (int) ChronoUnit.DAYS.between(checkIn, checkOut);
    }

    // Two stays overlap when they share at least one night.
    // This is the ONE place the overlap rule lives (P03 Step 1: write a rule once).
    public boolean overlaps(DateRange other) {
        return checkIn.isBefore(other.checkOut) && other.checkIn.isBefore(checkOut);
    }

    // My improvement (from P03): short text such as "12-14 Nov" for the View use case.
    public String shortText() {
        return checkIn.getDayOfMonth() + "-" + checkOut.getDayOfMonth() + " "
                + checkOut.getMonth().getDisplayName(TextStyle.SHORT, Locale.ENGLISH);
    }
}
