package hotelbooking.reservations;

import java.util.Map;

// P12c Step 5: what the store holds for one reservation's special request, read under a row lock.
public record SpecialRequestState(ReservationStatus status, String text, Map<String, Integer> version) {}
