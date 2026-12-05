package hotelbooking.api;

import hotelbooking.api.BookingSaga.SagaLog;
import hotelbooking.api.BookingSaga.SagaRun;
import hotelbooking.api.BookingSaga.State;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// P12c: saga_runs in a map, for the demo, the race and the tests.
public class InMemorySagaLog implements SagaLog {
    private final Map<String, SagaRun> runs = new HashMap<>();

    // The map is the whole table here, so checking a run's state and changing it inside one synchronized
    // block is this log's version of the row lock the compare-and-set takes in PostgreSQL.
    private final Object gate = new Object();

    @Override
    public void start(SagaRun run) {
        synchronized (gate) {
            runs.put(run.reservationId(), run);
        }
    }

    @Override
    public boolean move(SagaRun run, State fromState) {
        synchronized (gate) {
            if (runs.get(run.reservationId()).state() != fromState) return false;
            runs.put(run.reservationId(), run);
            return true;
        }
    }

    @Override
    public SagaRun find(String reservationId) {
        synchronized (gate) {
            return runs.get(reservationId);
        }
    }

    @Override
    public List<SagaRun> unfinished() {
        synchronized (gate) {
            return runs.values().stream()
                .filter(run -> run.state().unfinished())
                .sorted(Comparator.comparing(SagaRun::reservationId))
                .toList();
        }
    }
}
