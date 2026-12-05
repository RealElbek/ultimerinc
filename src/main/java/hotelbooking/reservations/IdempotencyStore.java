package hotelbooking.reservations;

// P11: the store of idempotency keys.
//
// It lives in the Reservations module, next to the reservations themselves, for one reason: the key
// and the booking must be written in the SAME transaction, and two modules holding two database
// connections cannot promise that. The key records which booking request produced which
// reservation, so this is its data.
public interface IdempotencyStore {
    // Try to claim the key. The key is the primary key of its table, so a second claim collides in
    // the database rather than in application code - which is also what makes two SIMULTANEOUS
    // attempts safe: the second waits for the first transaction to finish before it finds out.
    KeyClaim claim(String key, String requestHash);

    // The booking succeeded: record which reservation this key produced.
    void complete(String key, String reservationId);

    // The booking was refused, so the key must not stay behind: a later attempt has to be free to
    // try again. A rolled-back transaction would also undo the claim - this is the orderly case,
    // where nothing crashed and the server simply answered 409.
    void release(String key);

    // P12c: the saga decided "not booked" for this reservation, so the key that produced it goes, in
    // that same transaction. The saga knows the reservation, not the header the key came in.
    void releaseFor(String reservationId);
}
