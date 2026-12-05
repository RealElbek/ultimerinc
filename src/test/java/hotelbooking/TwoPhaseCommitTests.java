package hotelbooking;

// P12b: the coordinator's two rules, with two databases that only write down what they were asked.
//
// The real databases are in the reference check; these tests are about the order of the messages,
// which is the whole of two-phase commit: nobody commits before everybody has promised, and the
// decision is written before anybody is told.
// Run them with the other tests from the hotel-booking folder:  mvn -q test
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import hotelbooking.api.TwoPhaseCommit;
import hotelbooking.api.TwoPhaseCommit.DecisionLog;
import hotelbooking.api.TwoPhaseCommit.Outcome;
import hotelbooking.api.TwoPhaseCommit.Participant;
import org.junit.jupiter.api.Test;

// A participant that records each message in the SQL a real one would run, and votes as told.
class RecordingDatabase implements Participant {
    private final String name;
    private final List<String> events;
    private final boolean votesYes;

    RecordingDatabase(String name, List<String> events) {
        this(name, events, true);
    }

    RecordingDatabase(String name, List<String> events, boolean votesYes) {
        this.name = name;
        this.events = events;
        this.votesYes = votesYes;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public boolean prepare(String gid) {
        events.add("PREPARE TRANSACTION '" + gid + "'");
        return votesYes;
    }

    @Override
    public boolean commitPrepared(String gid) {
        events.add("COMMIT PREPARED '" + gid + "'");
        return true;
    }

    @Override
    public void rollbackPrepared(String gid) {
        events.add("ROLLBACK PREPARED '" + gid + "'");
    }
}

// The decisions table, as lines in the same list.
class RecordingLog implements DecisionLog {
    private final List<String> events;

    RecordingLog(List<String> events) {
        this.events = events;
    }

    @Override
    public boolean write(String transaction, String decision) {
        events.add("decisions: " + transaction + " " + decision);
        return true;
    }
}

class TwoPhaseCommitTests {
    @Test
    void the_decision_is_written_before_anybody_is_told_to_commit() {
        List<String> events = new ArrayList<>();
        TwoPhaseCommit coordinator = new TwoPhaseCommit(new RecordingLog(events));

        Outcome outcome = coordinator.commit("R101",
            List.of(new RecordingDatabase("booking", events), new RecordingDatabase("payment", events)));

        assertEquals(Outcome.COMMITTED, outcome);
        assertEquals(List.of(
            "PREPARE TRANSACTION 'booking-R101'",
            "PREPARE TRANSACTION 'payment-R101'",
            "decisions: R101 commit",
            "COMMIT PREPARED 'booking-R101'",
            "COMMIT PREPARED 'payment-R101'"), events);
    }

    @Test
    void a_no_from_payments_undoes_the_promise_of_bookings() {
        List<String> events = new ArrayList<>();
        TwoPhaseCommit coordinator = new TwoPhaseCommit(new RecordingLog(events));

        Outcome outcome = coordinator.commit("R101",
            List.of(new RecordingDatabase("booking", events), new RecordingDatabase("payment", events, false)));

        assertEquals(Outcome.ABORTED, outcome);
        // The payments database is told to undo too: its promise may have landed even if its answer
        // did not. Nobody is ever told to commit.
        assertEquals(List.of(
            "PREPARE TRANSACTION 'booking-R101'",
            "PREPARE TRANSACTION 'payment-R101'",
            "decisions: R101 abort",
            "ROLLBACK PREPARED 'booking-R101'",
            "ROLLBACK PREPARED 'payment-R101'"), events);
    }
}
