package hotelbooking.rooms;

import java.util.List;

// Rooms' public contract: which rooms the hotel sells. From P07 they come from a database.
// Other modules may use this interface, never the classes in rooms.internal.
public interface RoomCatalog {
    List<Room> all();
}
