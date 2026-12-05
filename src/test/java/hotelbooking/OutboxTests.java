package hotelbooking;

// P12c Step 2: the outbox, the relay and the email service, with the database and the broker replaced by
// lists - so the order of publish and mark, and what a second delivery does, can be checked without Docker.
// Run them with the other tests from the hotel-booking folder:  mvn -q test
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import hotelbooking.notifications.Confirmation;
import hotelbooking.notifications.NotificationSender;
import hotelbooking.notifications.internal.EmailService;
import hotelbooking.notifications.internal.Note;
import hotelbooking.notifications.internal.OutboxNotificationSender;
import hotelbooking.notifications.internal.OutboxRelay;
import hotelbooking.notifications.internal.RedisStreamBroker.Delivery;
import org.junit.jupiter.api.Test;

class OutboxTests {
    // As PostgreSQL writes a jsonb value back: keys in its own order, a space after each colon and comma.
    static final String PAYLOAD = "{\"room\": \"R7\", \"checkIn\": \"2026-11-12\", \"checkOut\": \"2026-11-14\", "
        + "\"guestEmail\": \"maya@example.com\", \"reservationId\": \"R101\"}";

    // The outbox table as a list. events records every call, in order, so a test can read the order.
    static class ListOutbox implements OutboxRelay.Outbox {
        final List<Note> notes = List.of(new Note(9001, OutboxNotificationSender.CONFIRMED_EVENT, "R101", PAYLOAD));
        final Set<Long> sent = new HashSet<>();
        final List<String> events;

        ListOutbox(List<String> events) {
            this.events = events;
        }

        @Override
        public Note lockNextUnsent() {
            return notes.stream().filter(note -> !sent.contains(note.id())).findFirst().orElse(null);
        }

        @Override
        public void markSent(long noteId) {
            events.add("mark " + noteId);
            sent.add(noteId);
        }
    }

    static class ListBroker implements OutboxRelay.Publisher {
        final List<Long> published = new ArrayList<>();
        final List<String> events;

        ListBroker(List<String> events) {
            this.events = events;
        }

        @Override
        public void publish(Note note) {
            events.add("publish " + note.id());
            published.add(note.id());
        }

        @Override
        public void reconnect() {
            // A list never loses its connection.
        }
    }

    // Stands in for the process dying: nothing after it runs.
    static class Crash extends RuntimeException {
        Crash(String message) {
            super(message);
        }
    }

    static class SetEmailLog implements EmailService.EmailLog {
        final Set<Long> handled = new HashSet<>();

        @Override
        public boolean record(long noteId, String reservationId) {
            return handled.add(noteId);
        }
    }

    static class CountingSender implements NotificationSender {
        int sent;

        @Override
        public void sendConfirmation(Confirmation confirmation) {
            sent++;
        }
    }

    @Test
    void the_relay_publishes_a_note_before_it_marks_it_sent() throws Exception {
        List<String> events = new ArrayList<>();
        ListOutbox outbox = new ListOutbox(events);
        ListBroker broker = new ListBroker(events);

        assertTrue(OutboxRelay.relayOne(outbox, broker, noteId -> { }));
        assertFalse(OutboxRelay.relayOne(outbox, broker, noteId -> { }), "nothing left to send");

        assertEquals(List.of("publish 9001", "mark 9001"), events);
    }

    @Test
    void a_relay_that_dies_before_marking_publishes_the_note_again() throws Exception {
        List<String> events = new ArrayList<>();
        ListOutbox outbox = new ListOutbox(events);
        ListBroker broker = new ListBroker(events);

        // Published, then the process dies.
        assertThrows(Crash.class, () -> OutboxRelay.relayOne(outbox, broker, noteId -> {
            throw new Crash("stopped after publishing note " + noteId);
        }));
        OutboxRelay.relayOne(outbox, broker, noteId -> { }); // the restarted relay finds it unsent

        assertEquals(List.of(9001L, 9001L), broker.published, "at least once: the note went out twice");
        assertEquals(Set.of(9001L), outbox.sent);
    }

    @Test
    void a_note_handed_over_twice_sends_one_email() throws Exception {
        SetEmailLog emails = new SetEmailLog();
        CountingSender sender = new CountingSender();
        Note note = new Note(9001, OutboxNotificationSender.CONFIRMED_EVENT, "R101", PAYLOAD);

        boolean first = EmailService.handle(new Delivery("1796038504950-0", note), emails, sender);
        boolean second = EmailService.handle(new Delivery("1796038505152-0", note), emails, sender); // same note, a second entry

        assertEquals(List.of(true, false), List.of(first, second));
        assertEquals(1, sender.sent);
    }
}
