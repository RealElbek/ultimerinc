package hotelbooking.reservations;

import java.util.Map;

// P12c Step 5: what happened to one edit of a special request. text and version are set only when it was
// APPLIED: the request and the version that are stored now.
public record SpecialRequestEdit(Outcome outcome, String text, Map<String, Integer> version) {
    public enum Outcome {
        APPLIED,    // the text and its new version are stored (also: the same edit sent again)
        STALE,      // the edit was based on an older version: nothing changed, read it again
        CLASH,      // neither side saw the other: both are kept in clashes for the front desk
        AHEAD,      // the edit claims changes from this machine that it never made: refused
        NOT_FOUND   // no Confirmed reservation with this id
    }

    public SpecialRequestEdit(Outcome outcome) {
        this(outcome, null, null);
    }
}
