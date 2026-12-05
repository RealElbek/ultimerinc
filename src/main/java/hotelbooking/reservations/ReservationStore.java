package hotelbooking.reservations;

import java.util.Map;
import hotelbooking.rooms.Room;

// What BookingService needs from storage. Today a list in memory; from P07 a database.
public interface ReservationStore {
    int count();

    // P12c: true when a Pending or a Confirmed reservation holds the room for at least one of these nights.
    boolean hasOverlap(Room room, DateRange stay);

    // The id for the next reservation.
    //
    // The store owns this, because only the store can hand out an id that no other request can
    // also be given. Counting the rows and adding one cannot: two requests that count before either
    // has saved both get R101, and the second INSERT then fails on the primary key instead of on
    // the booking rule. That is exactly what happens here, because Spring wraps each request in one
    // transaction, so an uncommitted row is invisible to the other request's count.
    // PostgreSQL answers from a sequence; the list store counts, which is safe there because it
    // holds a lock.
    String nextReservationId();

    // Writes the reservation.
    //
    // Throws OverlapRejectedException if writing it would give the room two reservations that hold it
    // (Pending or Confirmed) covering the same night. The pre-check in hold usually catches that first;
    // this promise is what makes the rule true when two requests check at the same moment.
    void save(Reservation reservation);

    // Returns null when no reservation has that id. Asked twice in one transaction, it hands back the same
    // Reservation, so a change made through one is never lost to the other.
    Reservation find(String id);

    // Confirmed reservations only: a Pending one holds the room but is not booked yet.
    int countConfirmed(Room room, DateRange stay);

    // P12c Step 5: the special request, read under a row lock (null when there is no such reservation),
    // and the two ways to write it.
    SpecialRequestState lockSpecialRequest(String id);

    void writeSpecialRequest(String id, String text, Map<String, Integer> version);

    void keepClash(String id, SpecialRequestState kept, String otherText, Map<String, Integer> otherVersion);
}
