package hotelbooking.reservations.internal;

import hotelbooking.reservations.IdempotencyStore;
import hotelbooking.reservations.KeyClaim;
import java.util.HashMap;
import java.util.Map;

// Keeps idempotency keys in a map, the way InMemoryReservationStore keeps reservations in a list.
// The tests use it; the real app uses PostgresIdempotencyStore.
public class InMemoryIdempotencyStore implements IdempotencyStore {
    private record Entry(String requestHash, String reservationId) {}

    private final Map<String, Entry> keys = new HashMap<>();

    // The map is the whole table here, so checking and adding inside one synchronized block is this
    // store's version of the primary key: two simultaneous claims cannot both succeed.
    private final Object gate = new Object();

    @Override
    public KeyClaim claim(String key, String requestHash) {
        synchronized (gate) {
            Entry stored = keys.get(key);
            if (stored != null) return new KeyClaim(false, stored.requestHash(), stored.reservationId());
            keys.put(key, new Entry(requestHash, null));
            return new KeyClaim(true, null, null);
        }
    }

    @Override
    public void complete(String key, String reservationId) {
        synchronized (gate) {
            keys.put(key, new Entry(keys.get(key).requestHash(), reservationId));
        }
    }

    // The booking was refused, so the key must not stay: a later attempt has to be free to try
    // again. In PostgreSQL the rolled-back transaction does this; here it is explicit.
    @Override
    public void release(String key) {
        synchronized (gate) {
            keys.remove(key);
        }
    }

    @Override
    public void releaseFor(String reservationId) {
        synchronized (gate) {
            keys.values().removeIf(entry -> reservationId.equals(entry.reservationId()));
        }
    }
}
