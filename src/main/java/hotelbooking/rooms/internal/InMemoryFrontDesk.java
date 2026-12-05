package hotelbooking.rooms.internal;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import hotelbooking.rooms.FrontDesk;
import hotelbooking.rooms.Room;

// P12c: the rooms out of service, as a set of room numbers. Empty means every room is in service.
public class InMemoryFrontDesk implements FrontDesk {
    // A set several threads may read while a test changes it: the race asks from two threads at once.
    private final Set<String> outOfService = ConcurrentHashMap.newKeySet();

    @Override
    public boolean inService(Room room) {
        return !outOfService.contains(room.number());
    }

    // P12c Step 4: the front desk takes a room out of service - a test does it between two steps of a booking.
    public void takeOutOfService(String roomNumber) {
        outOfService.add(roomNumber);
    }
}
