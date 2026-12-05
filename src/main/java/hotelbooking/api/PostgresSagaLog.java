package hotelbooking.api;

import hotelbooking.api.BookingSaga.Outcome;
import hotelbooking.api.BookingSaga.SagaLog;
import hotelbooking.api.BookingSaga.SagaRun;
import hotelbooking.api.BookingSaga.State;
import jakarta.persistence.EntityManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.Session;

// P12c: saga_runs in the hotel database, on the EntityManager of the step's own transaction - plain JDBC on
// that transaction's connection, as the Reservations stores write theirs.
public class PostgresSagaLog implements SagaLog {
    private static final String COLUMNS = "reservation_id, state, guest_email, amount, charge_request, refund_request, outcome, note";

    private final EntityManager db;

    public PostgresSagaLog(EntityManager db) {
        this.db = db;
    }

    @Override
    public void start(SagaRun run) {
        db.unwrap(Session.class).doWork(connection -> {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO saga_runs (reservation_id, state, guest_email, amount, charge_request) VALUES (?, ?, ?, ?, ?)")) {
                insert.setString(1, run.reservationId());
                insert.setString(2, run.state().text());
                insert.setString(3, run.guestEmail());
                insert.setBigDecimal(4, run.amount());
                insert.setString(5, run.chargeRequest());
                insert.executeUpdate();
            }
        });
    }

    @Override
    public boolean move(SagaRun run, State fromState) {
        return db.unwrap(Session.class).doReturningWork(connection -> {
            try (PreparedStatement update = connection.prepareStatement("""
                    UPDATE saga_runs SET state = ?, refund_request = ?, outcome = ?, note = ?, updated_at = now()
                    WHERE reservation_id = ? AND state = ?""")) {
                update.setString(1, run.state().text());
                update.setString(2, run.refundRequest());
                update.setString(3, run.outcome() == null ? null : run.outcome().text());
                update.setString(4, run.note());
                update.setString(5, run.reservationId());
                update.setString(6, fromState.text());
                return update.executeUpdate() == 1;
            }
        });
    }

    @Override
    public SagaRun find(String reservationId) {
        List<SagaRun> found = select("SELECT " + COLUMNS + " FROM saga_runs WHERE reservation_id = ?", reservationId);
        return found.isEmpty() ? null : found.get(0);
    }

    @Override
    public List<SagaRun> unfinished() {
        return select("SELECT " + COLUMNS + " FROM saga_runs WHERE state IN ('room_reserved', 'charged', 'compensating')"
            + " ORDER BY reservation_id");
    }

    private List<SagaRun> select(String sql, String... values) {
        return db.unwrap(Session.class).doReturningWork(connection -> {
            try (PreparedStatement select = connection.prepareStatement(sql)) {
                for (int index = 0; index < values.length; index++) {
                    select.setString(index + 1, values[index]);
                }
                List<SagaRun> runs = new ArrayList<>();
                try (ResultSet row = select.executeQuery()) {
                    while (row.next()) runs.add(toRun(row));
                }
                return runs;
            }
        });
    }

    private static SagaRun toRun(ResultSet row) throws SQLException {
        String outcome = row.getString("outcome");
        return new SagaRun(row.getString("reservation_id"), State.fromText(row.getString("state")), row.getString("guest_email"),
            row.getBigDecimal("amount"), row.getString("charge_request"), row.getString("refund_request"),
            outcome == null ? null : Outcome.fromText(outcome), row.getString("note"));
    }
}
