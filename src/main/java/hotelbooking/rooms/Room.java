package hotelbooking.rooms;

// Plain data: two Room values with the same number and type are equal,
// which is how the store recognises "the same room".
public record Room(String number, String type) {}
