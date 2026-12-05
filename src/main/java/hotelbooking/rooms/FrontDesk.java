package hotelbooking.rooms;

// P12c: the front desk knows which rooms are out of service today - a burst pipe, a broken lock. It is
// asked live, every time: a room can go out of service while a booking of it is being made.
public interface FrontDesk {
    boolean inService(Room room);
}
