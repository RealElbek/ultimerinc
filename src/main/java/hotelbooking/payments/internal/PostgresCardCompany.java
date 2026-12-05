package hotelbooking.payments.internal;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;
import hotelbooking.payments.CardCompany;
import hotelbooking.payments.ChargeStatus;
import hotelbooking.payments.RefundStatus;

// P12c: the card company - given to you whole, because in real life it is somebody else's code.
//
// Read it for one idea: every call carries a request id, and the card company writes down what it decided
// for that id in the same transaction as the money. Asked again, it answers from that record.
//
// Its database is the payments service in docker-compose.yml. Every call is one transaction on a
// connection of its own, committed before it answers - nothing waits for the hotel.
public class PostgresCardCompany implements CardCompany {
    private final DataSource payments;

    public PostgresCardCompany(DataSource payments) {
        this.payments = payments;
    }

    @Override
    public ChargeStatus charge(String requestId, String reservationId, String guestEmail, BigDecimal amount) {
        try (Connection connection = payments.getConnection()) {
            connection.setAutoCommit(false);
            ChargeStatus charged = decideCharge(connection, requestId, reservationId, guestEmail, amount);
            connection.commit();
            return charged;
        } catch (SQLException failure) {
            if (!unreachable(failure)) throw new IllegalStateException("The charge " + requestId + " failed.", failure);
            return ChargeStatus.UNAVAILABLE;
        }
    }

    private static ChargeStatus decideCharge(Connection connection, String requestId, String reservationId, String guestEmail,
                                             BigDecimal amount) throws SQLException {
        // 1. Claim the request id. Seen before: the answer is whatever was decided then.
        if (!claim(connection, requestId, reservationId, guestEmail, "charge", amount)) {
            return kindOf(connection, requestId).equals("charge") ? ChargeStatus.CHARGED : ChargeStatus.DECLINED;
        }
        // 2. Take the money - only from an open card with enough on it.
        try (PreparedStatement take = connection.prepareStatement(
                "UPDATE accounts SET balance = balance - ? WHERE guest_email = ? AND NOT closed AND balance >= ?")) {
            take.setBigDecimal(1, amount);
            take.setString(2, guestEmail);
            take.setBigDecimal(3, amount);
            if (take.executeUpdate() > 0) return ChargeStatus.CHARGED;
        }
        // A decline is a decision too, kept under the same id: asked again, it stays Declined.
        try (PreparedStatement decline = connection.prepareStatement(
                "UPDATE charges SET kind = 'declined', amount = 0 WHERE request_id = ?")) {
            decline.setString(1, requestId);
            decline.executeUpdate();
        }
        return ChargeStatus.DECLINED;
    }

    @Override
    public RefundStatus refund(String requestId, String chargeRequest, String reservationId, String guestEmail,
                               BigDecimal amount) {
        try (Connection connection = payments.getConnection()) {
            connection.setAutoCommit(false);
            RefundStatus refunded = decideRefund(connection, requestId, chargeRequest, reservationId, guestEmail, amount);
            if (refunded == RefundStatus.REFUSED) {
                connection.rollback(); // no refund row: the hotel still owes this money
            } else {
                connection.commit();
            }
            return refunded;
        } catch (SQLException failure) {
            if (!unreachable(failure)) throw new IllegalStateException("The refund " + requestId + " failed.", failure);
            return RefundStatus.UNAVAILABLE;
        }
    }

    private static RefundStatus decideRefund(Connection connection, String requestId, String chargeRequest, String reservationId,
                                             String guestEmail, BigDecimal amount) throws SQLException {
        // 1. Void the charge id first. A row back means it was never charged - and now never will be: a
        //    charge still on its way meets this row and answers Declined.
        if (claim(connection, chargeRequest, reservationId, guestEmail, "void", BigDecimal.ZERO)) return RefundStatus.REFUNDED;
        if (!kindOf(connection, chargeRequest).equals("charge")) {
            return RefundStatus.REFUNDED; // declined or already voided: nothing was taken
        }
        // 2. Claim the refund's own id: seen before means it was already given back.
        if (!claim(connection, requestId, reservationId, guestEmail, "refund", amount)) return RefundStatus.REFUNDED;
        // 3. Give the money back - a closed card cannot take it.
        try (PreparedStatement give = connection.prepareStatement(
                "UPDATE accounts SET balance = balance + ? WHERE guest_email = ? AND NOT closed")) {
            give.setBigDecimal(1, amount);
            give.setString(2, guestEmail);
            return give.executeUpdate() > 0 ? RefundStatus.REFUNDED : RefundStatus.REFUSED;
        }
    }

    // Writes the decision for a request id the card company has not seen. False when it has: the row that
    // is already there is the answer.
    private static boolean claim(Connection connection, String requestId, String reservationId, String guestEmail, String kind,
                                 BigDecimal amount) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO charges (request_id, reservation_id, guest_email, kind, amount) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (request_id) DO NOTHING RETURNING request_id""")) {
            insert.setString(1, requestId);
            insert.setString(2, reservationId);
            insert.setString(3, guestEmail);
            insert.setString(4, kind);
            insert.setBigDecimal(5, amount);
            try (ResultSet row = insert.executeQuery()) {
                return row.next();
            }
        }
    }

    // What was decided for a request id the card company has seen.
    private static String kindOf(Connection connection, String requestId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement("SELECT kind FROM charges WHERE request_id = ?")) {
            select.setString(1, requestId);
            try (ResultSet row = select.executeQuery()) {
                // Rows are never deleted, so one that collided is still there; if not, that is a real fault.
                if (!row.next()) throw new IllegalStateException("The charges row for " + requestId + " is gone.");
                return row.getString("kind");
            }
        }
    }

    // A connection that never got an answer has no SQLSTATE; classes 08 (connection exception) and 57
    // (operator intervention: shutting down, starting up) are the server saying the same. Anything else -
    // a deadlock, say - is a real fault, and the request answers 500.
    static boolean unreachable(SQLException failure) {
        String state = failure.getSQLState();
        return state == null || state.startsWith("08") || state.startsWith("57");
    }
}
