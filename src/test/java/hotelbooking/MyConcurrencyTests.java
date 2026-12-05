package hotelbooking;

// My improvement in P09: the race as a repeatable unit test. 20 guests ask for the same room and
// nights at the same moment, with a slow step so every one of them passes the pre-check before
// anyone saves. Before P09 this gave 20 Accepted; now the store's promise (OverlapRejectedException)
// must leave exactly one Accepted and 19 Unavailable.
// P12c: booking is a saga now; the booking rule is enforced in its first step, hold(), so that is
// where the race is tested: exactly one Held.
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import hotelbooking.notifications.internal.EmailNotificationSender;
import hotelbooking.reservations.BookingService;
import hotelbooking.reservations.DateRange;
import hotelbooking.reservations.Guest;
import hotelbooking.reservations.internal.InMemoryReservationStore;
import hotelbooking.rooms.Room;
import hotelbooking.rooms.internal.InMemoryFrontDesk;
import org.junit.jupiter.api.Test;

class MyConcurrencyTests {
    static final Room R7 = new Room("R7", "Standard");

    @Test
    void twentyGuestsAtTheSameMomentGetExactlyOneRoom() throws Exception {
        InMemoryReservationStore store = new InMemoryReservationStore();
        BookingService service = new BookingService(List.of(R7), store, new InMemoryFrontDesk(), new EmailNotificationSender(), 100);
        DateRange stay = new DateRange(LocalDate.of(2026, 11, 12), LocalDate.of(2026, 11, 14));
        ExecutorService pool = Executors.newFixedThreadPool(20);
        CountDownLatch go = new CountDownLatch(1); // all 20 start together
        List<Future<String>> answers = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            Guest guest = new Guest("Guest" + i, "guest" + i + "@example.com");
            answers.add(pool.submit(() -> { go.await(); return service.hold(guest, R7, stay).outcome(); }));
        }
        go.countDown();
        int accepted = 0, unavailable = 0;
        for (Future<String> answer : answers) {
            String outcome = answer.get();
            if (outcome.equals("Held")) accepted++; // P12c: step 1 of the saga holds the room
            if (outcome.equals("Unavailable")) unavailable++;
        }
        pool.shutdown();
        assertEquals(1, accepted, "exactly one guest gets R7");
        assertEquals(19, unavailable, "everyone else is told Unavailable");
        assertEquals(1, store.count(), "the store holds one reservation for the room");
    }
}
