package hotelbooking.rooms.internal;

import hotelbooking.rooms.FrontDesk;
import hotelbooking.rooms.Room;
import jakarta.persistence.EntityManager;
import java.util.List;

// P12c: reads rooms.in_service on the caller's EntityManager, so the answer is part of that transaction.
public class PostgresFrontDesk implements FrontDesk {
    private final EntityManager db;

    public PostgresFrontDesk(EntityManager db) {
        this.db = db;
    }

    // A query, not the RoomRow entity: an entity read once is kept for the rest of the transaction, and
    // the front desk must be asked afresh every time. A room that is not in the table is not in service.
    @Override
    public boolean inService(Room room) {
        List<?> answer = db.createNativeQuery("SELECT in_service FROM rooms WHERE number = ?1")
            .setParameter(1, room.number())
            .getResultList();
        return !answer.isEmpty() && Boolean.TRUE.equals(answer.get(0));
    }
}
