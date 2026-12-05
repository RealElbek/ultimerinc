package hotelbooking.payments.internal;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import javax.sql.DataSource;
import hotelbooking.payments.PaymentService;
import hotelbooking.payments.PaymentStatus;

// P12b: takes deposits in the payments database, in the request's own transaction there.
//
// Main creates one per request, as it does a PostgresReservationStore. The transaction begins with
// the first deposit, so a cancel or a read never connects to the payments database. Nothing here
// commits: the unit of work decides that, for both databases together.
public class PostgresPaymentService implements PaymentService, AutoCloseable {
    private final DataSource payments;
    // The connection that holds this request's transaction, from the first deposit on.
    private Connection transaction;
    // P12b: the reservation this request took a deposit for. The unit of work reads it to know
    // that the request changed two databases, and names the two-phase commit after it.
    private String takenFor;

    public PostgresPaymentService(DataSource payments) {
        this.payments = payments;
    }

    @Override
    public PaymentStatus takeDeposit(String reservationId, String guestEmail, BigDecimal amount) {
        try {
            Connection connection = begin();
            // Only an account with enough money matches, so a guest who cannot pay changes nothing.
            // The CHECK (balance >= 0) in db/payments.sql would refuse it too; this way it is an
            // answer rather than an error.
            try (PreparedStatement take = connection.prepareStatement(
                    "UPDATE accounts SET balance = balance - ? WHERE guest_email = ? AND balance >= ?")) {
                take.setBigDecimal(1, amount);
                take.setString(2, guestEmail);
                take.setBigDecimal(3, amount);
                if (take.executeUpdate() == 0) return PaymentStatus.DECLINED;
            }
            try (PreparedStatement record = connection.prepareStatement(
                    "INSERT INTO payments (reservation_id, guest_email, amount) VALUES (?, ?, ?)")) {
                record.setString(1, reservationId);
                record.setString(2, guestEmail);
                record.setBigDecimal(3, amount);
                record.executeUpdate();
            }
        } catch (SQLException failure) {
            // The payments database is stopped or stopped answering: nothing is known about the
            // money, so the booking must not go ahead. Any other failure is a bug, not an answer.
            if (unreachable(failure)) return PaymentStatus.UNAVAILABLE;
            throw new IllegalStateException("Taking the deposit for " + reservationId + " failed.", failure);
        }
        takenFor = reservationId;
        return PaymentStatus.PAID;
    }

    // The transaction begins with the first deposit: a connection from the pool, autocommit off.
    private Connection begin() throws SQLException {
        if (transaction == null) {
            transaction = payments.getConnection();
            transaction.setAutoCommit(false);
        }
        return transaction;
    }

    // The reservation this request took a deposit for, or null when it took none.
    public String takenFor() {
        return takenFor;
    }

    // The connection that holds this request's transaction, or null when no deposit was asked for.
    // Main hands it to the two-phase commit.
    public Connection transaction() {
        return transaction;
    }

    // The end of the request: the connection goes back to its pool, which rolls back whatever it
    // holds that was neither committed nor prepared. A request that asked for no deposit has none.
    @Override
    public void close() {
        if (transaction == null) return;
        try {
            transaction.close();
        } catch (SQLException failure) {
            throw new IllegalStateException("The payments transaction could not be rolled back.", failure);
        }
    }

    // Whether the payments database could not be reached, or stopped answering. SQLSTATE class 08 is
    // a connection exception and class 57 the server stopping or starting up; the pool reports "no
    // connection within its two seconds" as SQLTransientConnectionException, sometimes with no SQLSTATE.
    private static boolean unreachable(SQLException failure) {
        String state = failure.getSQLState();
        return failure instanceof SQLTransientConnectionException
            || (state != null && (state.startsWith("08") || state.startsWith("57")));
    }
}
