package hotelbooking;

// P12c Step 5: comparing two version vectors, counter by counter.
// Run them with the other tests from the hotel-booking folder:  mvn -q test
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import hotelbooking.reservations.Versions;
import hotelbooking.reservations.Versions.Comparison;
import org.junit.jupiter.api.Test;

class VersionTests {
    @Test
    void an_edit_that_saw_exactly_what_is_stored_is_the_same() {
        assertEquals(Comparison.SAME, Versions.compare(Map.of("A", 2, "B", 1), Map.of("A", 2, "B", 1)));
    }

    @Test
    void an_edit_that_missed_a_stored_change_is_older() {
        assertEquals(Comparison.OLDER, Versions.compare(Map.of("A", 1, "B", 1), Map.of("A", 2, "B", 1)));
    }

    @Test
    void an_edit_that_saw_everything_and_more_is_newer_and_moves_this_machine_on() {
        assertEquals(Comparison.NEWER, Versions.compare(Map.of("A", 1, "B", 1), Map.of("A", 1)));
        assertEquals(Map.of("A", 2, "B", 1), Versions.advance(Map.of("A", 1, "B", 1), Map.of("A", 1)));
    }

    @Test
    void two_edits_that_never_saw_each_other_clash() {
        // The tablet's {"B": 1} has no A at all: a machine missing from one side counts as 0 there.
        assertEquals(Comparison.CLASH, Versions.compare(Map.of("B", 1), Map.of("A", 1)));
    }
}
