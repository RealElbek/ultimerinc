package hotelbooking.reservations;

// Plain data: who the reservation is for. A record gives equals/hashCode/toString for free.
public record Guest(String name, String email) {}
