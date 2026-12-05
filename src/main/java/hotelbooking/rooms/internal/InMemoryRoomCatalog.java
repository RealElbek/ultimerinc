package hotelbooking.rooms.internal;

import java.util.List;
import hotelbooking.rooms.Room;
import hotelbooking.rooms.RoomCatalog;

// Rooms' internal code: keeps the hotel's rooms in a list. Only Main creates it.
public class InMemoryRoomCatalog implements RoomCatalog {
    private final List<Room> rooms;

    public InMemoryRoomCatalog(List<Room> rooms) {
        this.rooms = List.copyOf(rooms); // a copy, so nobody outside can change our list
    }

    @Override
    public List<Room> all() {
        return rooms;
    }
}
