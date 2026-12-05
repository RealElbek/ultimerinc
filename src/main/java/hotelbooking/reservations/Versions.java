package hotelbooking.reservations;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

// P12c Step 5: one counter per machine, stored beside a booking - a version vector.
//
// The hotel app is machine A. The front desk's tablet keeps its own copy of a booking when the Wi-Fi drops,
// accepts changes there and counts them as machine B. When it reconnects, its edit arrives with the version
// it was based on, and comparing the two versions counter by counter tells "you are behind" from "you two
// changed it without seeing each other".
public final class Versions {
    // This app's own name in a version. Two instances on one database are still one machine: they share one
    // copy of every booking, so they share one counter.
    public static final String MACHINE = "A";

    public enum Comparison {
        SAME,   // the edit saw exactly what is stored
        OLDER,  // the edit missed a change that is stored: refuse it
        NEWER,  // the edit saw everything stored, and more
        CLASH   // each side has a change the other never saw: keep both
    }

    private Versions() {
    }

    // Counter by counter; a machine missing from one side counts as 0 there.
    public static Comparison compare(Map<String, Integer> basedOn, Map<String, Integer> stored) {
        record Counters(int mine, int theirs) {}
        List<Counters> pairs = machines(basedOn, stored).stream()
            .map(machine -> new Counters(basedOn.getOrDefault(machine, 0), stored.getOrDefault(machine, 0)))
            .toList();
        if (pairs.stream().allMatch(pair -> pair.mine() == pair.theirs())) return Comparison.SAME;
        if (pairs.stream().allMatch(pair -> pair.mine() <= pair.theirs())) return Comparison.OLDER;
        if (pairs.stream().allMatch(pair -> pair.mine() >= pair.theirs())) return Comparison.NEWER;
        return Comparison.CLASH;
    }

    // The version after this machine accepts an edit: every change either side has seen, plus one.
    public static Map<String, Integer> advance(Map<String, Integer> basedOn, Map<String, Integer> stored) {
        Map<String, Integer> merged = new TreeMap<>();
        for (String machine : machines(basedOn, stored)) {
            merged.put(machine, Math.max(basedOn.getOrDefault(machine, 0), stored.getOrDefault(machine, 0)));
        }
        merged.merge(MACHINE, 1, Integer::sum);
        return merged;
    }

    // Every machine either version has a counter for.
    private static Set<String> machines(Map<String, Integer> basedOn, Map<String, Integer> stored) {
        Set<String> machines = new TreeSet<>(basedOn.keySet());
        machines.addAll(stored.keySet());
        return machines;
    }
}
