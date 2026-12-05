package hotelbooking.api;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javax.sql.DataSource;

// P12b: one booking committed in two databases - both, or neither.
//
// A booking now writes the reservation in the hotel database and takes the deposit in the payments
// database. Each database commits on its own, so committing one and then the other leaves a moment in
// which half the job is done. TwoPhaseCommit closes that gap the way L06.3 showed:
//
//   phase one   ask each database to PREPARE: do all the work, hold the locks, write a promise to disk
//   decision    write "commit" in the coordinator's own table, before anybody is told
//   phase two   tell each database to COMMIT PREPARED
//
// It lives beside the API, outside the four modules, like the read router: it is about how a request's
// work is committed, not about rooms, reservations or money.
public class TwoPhaseCommit {
    public enum Outcome { COMMITTED, ABORTED }

    // One database taking part in a two-phase commit.
    public interface Participant {
        // "booking" or "payment": the first half of its global transaction name.
        String name();

        // Phase one. True is a yes - the work is done, held and promised; false is a no.
        boolean prepare(String gid);

        // Phase two. True when the promise has been made permanent.
        boolean commitPrepared(String gid);

        // Undoes a promise, if there is one under this name.
        void rollbackPrepared(String gid);
    }

    public interface DecisionLog {
        // Writes the decision and commits it. True only when it is safely on disk.
        boolean write(String transaction, String decision);
    }

    // The commit decision may or may not be on disk, so nothing may be finished or undone.
    public static class DecisionNotWritten extends RuntimeException {
        public DecisionNotWritten(String transaction) {
            super(transaction);
        }
    }

    private final DecisionLog log;
    private final Consumer<String> betweenPhases;

    public TwoPhaseCommit(DecisionLog log) {
        this(log, transaction -> { });
    }

    public TwoPhaseCommit(DecisionLog log, Consumer<String> betweenPhases) {
        this.log = log;
        // Called after the decision is written and before anybody is told. HOTEL_CRASH_BETWEEN_PHASES
        // makes it stop the process there (Step 5); otherwise it does nothing.
        this.betweenPhases = betweenPhases;
    }

    // Commits the work every participant holds for this request, or none of it.
    //
    // transaction names the job (R101); each participant's global transaction is
    // "<its name>-<transaction>", booking-R101 and payment-R101.
    public Outcome commit(String transaction, List<Participant> participants) {
        // Phase one: everybody promises, or nobody commits.
        List<Participant> asked = new ArrayList<>();
        for (Participant participant : participants) {
            asked.add(participant);
            if (!participant.prepare(participant.name() + "-" + transaction)) {
                abort(transaction, asked);
                return Outcome.ABORTED;
            }
        }

        // The decision, on the coordinator's own table, before anybody is told. If it cannot be
        // written, it is unknown whether it was: both stay prepared, and a person decides.
        if (!log.write(transaction, "commit")) {
            String names = participants.stream().map(participant -> participant.name() + "-" + transaction)
                .collect(Collectors.joining(" and "));
            System.out.println("Not finished: " + names + " are prepared and the decision for " + transaction
                + " may not be written; read the decisions table and finish both by hand (docs/two-databases.md).");
            throw new DecisionNotWritten(transaction);
        }
        betweenPhases.accept(transaction);

        // Phase two: a participant that promised may not refuse, and the decision may not be taken
        // back. One that does not answer is finished later, by hand - never undone.
        for (Participant participant : participants) {
            String gid = participant.name() + "-" + transaction;
            if (!participant.commitPrepared(gid)) {
                System.out.println("Not finished: COMMIT PREPARED '" + gid + "' did not go through. The decision is commit, "
                    + "so finish it by hand (docs/two-databases.md).");
            }
        }
        return Outcome.COMMITTED;
    }

    private void abort(String transaction, List<Participant> asked) {
        // Nobody was told to commit, so undoing is safe. The row is for people reading the log: with
        // no row at all the answer would be the same, because "commit" is always written first.
        log.write(transaction, "abort");
        // Every participant that was asked, the one that did not promise included: if its answer was
        // lost on the way back, its promise may have landed. Each one knows which: a participant that
        // PostgreSQL answered "no" has nothing under that name, and leaves it alone.
        for (Participant participant : asked) {
            participant.rollbackPrepared(participant.name() + "-" + transaction);
        }
    }

    // The driver's messages can span several lines (a detail, a hint); a log line needs one.
    static String oneLine(SQLException error) {
        return String.join(" ", String.valueOf(error.getMessage()).trim().split("\\s+"));
    }

    // One PostgreSQL database in a two-phase commit, holding one request's open transaction.
    public static class PostgresParticipant implements Participant {
        // PostgreSQL's SQLSTATE for "prepared transaction ... does not exist": the promise never landed.
        private static final String UNDEFINED_OBJECT = "42704";

        // True when PostgreSQL itself answered PREPARE with an error. Then this transaction made no
        // promise, and the name may even be another transaction's (42710, "already in use").
        private boolean answeredNo;

        private final String name;
        private final Connection transaction;
        private final DataSource commits;

        public PostgresParticipant(String name, Connection transaction, DataSource commits) {
            this.name = name;
            // The request's own transaction there: PREPARE TRANSACTION turns it into a promise.
            this.transaction = transaction;
            // The coordinator's own small pool to the same database. COMMIT PREPARED may not run inside a
            // transaction block, and it must never wait for a connection a request is still holding.
            this.commits = commits;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public boolean prepare(String gid) {
            // gid is built from a reservation id the sequence handed out (R101), never from a request.
            try (Statement promise = transaction.createStatement()) {
                promise.execute("PREPARE TRANSACTION '" + gid + "'");
                return true;
            } catch (SQLException error) {
                // Classes 08 and 57 mean the answer never really came; any other is PostgreSQL saying no.
                String state = error.getSQLState();
                answeredNo = state != null && !state.startsWith("08") && !state.startsWith("57");
                System.out.println(gid + " did not promise (" + oneLine(error) + ").");
                return false;
            }
        }

        @Override
        public boolean commitPrepared(String gid) {
            try {
                finish("COMMIT PREPARED '" + gid + "'");
                return true;
            } catch (SQLException error) {
                System.out.println("COMMIT PREPARED '" + gid + "' failed (" + oneLine(error) + ").");
                return false;
            }
        }

        @Override
        public void rollbackPrepared(String gid) {
            // It said no out loud, so there is no promise of ours under this name - and undoing the name
            // could undo somebody else's job. Only a lost answer may hide a promise that landed.
            if (answeredNo) return;
            try {
                finish("ROLLBACK PREPARED '" + gid + "'");
            } catch (SQLException error) {
                if (UNDEFINED_OBJECT.equals(error.getSQLState())) return; // it never promised: nothing to undo
                System.out.println("Not finished: ROLLBACK PREPARED '" + gid + "' failed (" + oneLine(error) + "); undo it by hand.");
            }
        }

        // A connection from the coordinator's pool is in autocommit, outside any transaction block.
        private void finish(String statement) throws SQLException {
            try (Connection connection = commits.getConnection(); Statement finish = connection.createStatement()) {
                finish.execute(statement);
            }
        }
    }

    // The coordinator's log: the decisions table in the hotel database (db/init.sql).
    //
    // Each decision is its own short transaction on the coordinator's own pool, so it is committed -
    // and readable by anybody - before either database is told to finish.
    public static class PostgresDecisionLog implements DecisionLog {
        private final DataSource commits;

        public PostgresDecisionLog(DataSource commits) {
            this.commits = commits;
        }

        @Override
        public boolean write(String transaction, String decision) {
            // Autocommit: the INSERT is a transaction of its own, committed when executeUpdate returns.
            try (Connection connection = commits.getConnection();
                 PreparedStatement insert = connection.prepareStatement(
                     "INSERT INTO decisions (reservation_id, decision) VALUES (?, ?)")) {
                insert.setString(1, transaction);
                insert.setString(2, decision);
                insert.executeUpdate();
                return true;
            } catch (SQLException error) {
                System.out.println("The decision " + decision + " for " + transaction + " was not written (" + oneLine(error) + ").");
                return false;
            }
        }
    }
}
