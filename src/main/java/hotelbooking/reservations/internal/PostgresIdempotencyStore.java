package hotelbooking.reservations.internal;

import hotelbooking.reservations.IdempotencyStore;
import hotelbooking.reservations.KeyClaim;
import jakarta.persistence.EntityManager;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import org.hibernate.Session;

// Keeps idempotency keys in PostgreSQL, on the SAME connection as the reservations - the one
// holding the request's transaction, which is what puts the key and the booking in one transaction.
//
// It talks to that connection in plain JDBC rather than through JPA, for one reason. When a
// statement sent through JPA fails, Hibernate marks the whole transaction rollback-only, and a
// retry is FOUND by a failing INSERT. The retry's answer is a 201, and a 201 must commit, so the
// INSERT has to fail where Hibernate does not see it.
public class PostgresIdempotencyStore implements IdempotencyStore {
    // PostgreSQL's SQLSTATE for "this row already exists". It is the signal that this is a retry.
    private static final String UNIQUE_VIOLATION = "23505";

    private final EntityManager db;

    public PostgresIdempotencyStore(EntityManager db) {
        this.db = db;
    }

    @Override
    public KeyClaim claim(String key, String requestHash) {
        return db.unwrap(Session.class).doReturningWork(connection -> {
            // A savepoint, so a refused INSERT rolls back only this statement. Without it PostgreSQL
            // would abort the request's whole transaction, and the SELECT below could not run.
            Savepoint savepoint = connection.setSavepoint("claim_key");
            try {
                insert(connection, key, requestHash); // INSERT now: the primary key answers here
            } catch (SQLException failure) {
                if (!UNIQUE_VIOLATION.equals(failure.getSQLState())) {
                    throw failure; // anything else is a real fault, not a retry
                }
                connection.rollback(savepoint);
                KeyClaim stored = stored(connection, key);
                if (stored != null) return stored;
                // P12c: the key was there when the INSERT collided and is gone now - a saga decided
                // "not booked" and released it in between. So the key is free: claim it once more.
                insert(connection, key, requestHash);
                return new KeyClaim(true, null, null);
            }
            connection.releaseSavepoint(savepoint);
            return new KeyClaim(true, null, null);
        });
    }

    private static void insert(Connection connection, String key, String requestHash) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO idempotency_keys (key, request_hash) VALUES (?, ?)")) {
            insert.setString(1, key);
            insert.setString(2, requestHash);
            insert.executeUpdate();
        }
    }

    // The hash and the reservation the first request stored under this key, or null when the key is gone.
    private static KeyClaim stored(Connection connection, String key) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT request_hash, reservation_id FROM idempotency_keys WHERE key = ?")) {
            select.setString(1, key);
            try (ResultSet row = select.executeQuery()) {
                if (!row.next()) return null;
                return new KeyClaim(false, row.getString("request_hash"), row.getString("reservation_id"));
            }
        }
    }

    @Override
    public void complete(String key, String reservationId) {
        update("UPDATE idempotency_keys SET reservation_id = ? WHERE key = ?", reservationId, key);
    }

    @Override
    public void release(String key) {
        update("DELETE FROM idempotency_keys WHERE key = ?", key);
    }

    @Override
    public void releaseFor(String reservationId) {
        update("DELETE FROM idempotency_keys WHERE reservation_id = ?", reservationId);
    }

    private void update(String sql, String... values) {
        db.unwrap(Session.class).doWork(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int index = 0; index < values.length; index++) {
                    statement.setString(index + 1, values[index]);
                }
                statement.executeUpdate();
            }
        });
    }
}
