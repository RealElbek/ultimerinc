package hotelbooking.notifications.internal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.LongConsumer;
import javax.sql.DataSource;

// P12c Step 2: the relay. It publishes the outbox's notes to the broker - first publish, then mark sent -
// every 200 ms, on its own connection, for as long as the app runs.
//
// A relay that stopped at its first error would be the lost email again, so an error is printed and the
// next pass simply tries again.
public class OutboxRelay {
    // SQLSTATE classes that mean the database could not be reached: 08 connection exception, 57 operator
    // intervention (shutting down, starting up). The same rule as the card company's.
    private static final String[] UNREACHABLE_CLASSES = {"08", "57"};

    // One pass of the relay over the outbox table, inside one transaction.
    public interface Outbox {
        // The oldest note not sent yet, locked for this pass; null when there is none.
        Note lockNextUnsent() throws SQLException;

        void markSent(long noteId) throws SQLException;
    }

    public interface Publisher {
        void publish(Note note);

        void reconnect();
    }

    private final DataSource database;
    private final Publisher broker;
    private final LongConsumer beforeMark;
    private final CountDownLatch stopping = new CountDownLatch(1);

    // database is the relay's own pool of one hotel connection; beforeMark is where Step 2's crash switch
    // stops the app.
    public OutboxRelay(DataSource database, Publisher broker, LongConsumer beforeMark) {
        this.database = database;
        this.broker = broker;
        this.beforeMark = beforeMark;
    }

    // Publishes the oldest unsent note, then marks it sent. False when there was none.
    //
    // The order is the whole point. Marking first and crashing would lose the note for ever; publishing
    // first and crashing only sends it twice - and the email service skips a note it has already handled.
    public static boolean relayOne(Outbox outbox, Publisher broker, LongConsumer beforeMark) throws SQLException {
        Note note = outbox.lockNextUnsent();
        if (note == null) return false;
        broker.publish(note);           // 1. tell the broker
        beforeMark.accept(note.id());
        outbox.markSent(note.id());     // 2. only then write down that it was told
        return true;
    }

    public void start() {
        Thread loop = new Thread(this::run, "outbox-relay");
        loop.setDaemon(true);
        loop.start();
    }

    public void stop() {
        stopping.countDown();
    }

    // One pass: one transaction, one note. Closing a connection that was not committed - because the
    // broker or the database failed halfway - rolls the pass back, row lock and all.
    public boolean passOnce() throws SQLException {
        try (Connection connection = database.getConnection()) {
            connection.setAutoCommit(false);
            boolean published = relayOne(new PostgresOutbox(connection), broker, beforeMark);
            connection.commit();
            return published;
        }
    }

    private void run() {
        boolean failing = false;
        while (stopping.getCount() > 0) {
            boolean published;
            try {
                published = passOnce();
            } catch (Exception error) {
                // The loop's boundary: every failure ends here. Said once, not every second: the relay
                // keeps trying quietly until it works again.
                if (!failing) System.out.println("Relay: " + describe(error) + " - trying again every second.");
                failing = true;
                reconnectQuietly(broker);
                if (pause(1000)) return;
                continue;
            }
            if (failing) {
                System.out.println("Relay: publishing again.");
                failing = false;
            }
            // Nothing to send: look again in 200 ms. After a note, look again at once.
            if (!published && pause(200)) return;
        }
    }

    // Waits, or less if the relay is told to stop. True when it should stop.
    private boolean pause(long milliseconds) {
        try {
            return stopping.await(milliseconds, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return true;
        }
    }

    // What went wrong, in words that are the same in every course language.
    //
    // A broker or a database that cannot be reached is named plainly - the drivers' own messages differ
    // from language to language and come in the laptop's language. Anything else is a real fault, and its
    // own message is shown, on one line, so a missing table still says which table.
    public static String describe(Exception error) {
        if (RedisStreamBroker.didNotAnswer(error)) return "the broker did not answer";
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException database && unreachable(database.getSQLState())) {
                return "the hotel database did not answer";
            }
        }
        String message = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        String oneLine = String.join(" ", message.trim().split("\\s+"));
        return oneLine.length() > 200 ? oneLine.substring(0, 200) : oneLine;
    }

    // No SQLSTATE at all - the pool gave up waiting for a connection, say - or class 08 or 57.
    private static boolean unreachable(String state) {
        if (state == null) return true;
        for (String unreachableClass : UNREACHABLE_CLASSES) {
            if (state.startsWith(unreachableClass)) return true;
        }
        return false;
    }

    // After a failure, a new connection to the broker. If the broker is still down this fails too, which is
    // fine: the next pass finds out and tries again.
    public static void reconnectQuietly(Publisher broker) {
        try {
            broker.reconnect();
        } catch (RuntimeException stillDown) {
            // The broker is still down; the next pass tries again.
        }
    }

    // The relay's view of the outbox table for one pass: one transaction, one note.
    public static class PostgresOutbox implements Outbox {
        private final Connection connection;

        public PostgresOutbox(Connection connection) {
            this.connection = connection;
        }

        // FOR UPDATE SKIP LOCKED: the row stays locked until this pass commits, and a second relay (a second
        // app instance) skips it instead of publishing it at the same moment.
        @Override
        public Note lockNextUnsent() throws SQLException {
            try (PreparedStatement select = connection.prepareStatement("""
                    SELECT id, event, reservation_id, payload::text AS payload FROM outbox WHERE NOT sent
                    ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED""");
                 ResultSet row = select.executeQuery()) {
                if (!row.next()) return null;
                return new Note(row.getLong("id"), row.getString("event"), row.getString("reservation_id"),
                    row.getString("payload"));
            }
        }

        @Override
        public void markSent(long noteId) throws SQLException {
            try (PreparedStatement mark = connection.prepareStatement("UPDATE outbox SET sent = true WHERE id = ?")) {
                mark.setLong(1, noteId);
                mark.executeUpdate();
            }
        }
    }
}
