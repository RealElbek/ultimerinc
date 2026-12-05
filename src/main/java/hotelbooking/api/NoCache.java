package hotelbooking.api;

// My improvement in P08: a "cache" that never remembers anything.
// Start the app with HOTEL_CACHE=off and every search goes to PostgreSQL, exactly like P07.
// Two uses: (1) the cache experiment can measure "no cache" against "cache" without editing code;
// (2) in production, if Redis is down or the cache shows wrong data, it can be switched off with
//     one variable while the app keeps answering correctly (PostgreSQL is the source of truth).
public class NoCache implements AvailabilityCache.KeyValueStore {
    @Override
    public String get(String key) {
        return null; // always a miss
    }

    @Override
    public void set(String key, String value, int ttlSeconds) {
        // remember nothing
    }

    @Override
    public void increment(String key) {
        // nothing is cached, so nothing can be out of date
    }
}
