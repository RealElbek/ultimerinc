package hotelbooking.reservations;

// What the server found when it tried to claim a key.
//   claimed = true     nobody had used this key: this is a new request, so do the work
//   claimed = false    the key is already there, with the hash and the answer stored under it
public record KeyClaim(boolean claimed, String storedHash, String storedReservationId) {}
