package hotelbooking.notifications.internal;

import hotelbooking.notifications.NotificationSender;
import hotelbooking.notifications.internal.RedisStreamBroker.Delivery;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

// P12c Step 2: the email service. It reads notes from the broker and records the id of every note it
// emails, so a note handed over twice is emailed once - unless the service stops between sending that email
// and recording it. It reads every 200 ms, on its own connections, for as long as the app runs.
public class EmailService {
    // The email service's own record of the notes it has acted on - its inbox.
    public interface EmailLog {
        // True the first time this note id is recorded, false every time after.
        boolean record(long noteId, String reservationId) throws SQLException;
    }

    private final DataSource database;
    private final RedisStreamBroker broker;
    private final NotificationSender sender;
    private final CountDownLatch stopping = new CountDownLatch(1);

    // database is the email service's own pool of one hotel connection; sender is P10's email sender.
    public EmailService(DataSource database, RedisStreamBroker broker, NotificationSender sender) {
        this.database = database;
        this.broker = broker;
        this.sender = sender;
    }

    // Sends the note's email unless this note was handled before. True if an email went out.
    //
    // The note id decides, not the broker's entry id: a note the relay published twice arrives as two
    // entries with one note id, and must still be one email.
    public static boolean handle(Delivery delivery, EmailLog emails, NotificationSender sender) throws SQLException {
        Note note = delivery.note();
        if (!emails.record(note.id(), note.reservationId())) {
            System.out.println("Note " + note.id() + " again: already handled, no second email.");
            return false;
        }
        sender.sendConfirmation(note.confirmation());
        System.out.println("Email for " + note.reservationId() + " sent (note " + note.id() + ").");
        return true;
    }

    public void start() {
        Thread loop = new Thread(this::run, "email-service");
        loop.setDaemon(true);
        loop.start();
    }

    public void stop() {
        stopping.countDown();
    }

    public int passOnce() throws SQLException {
        int handled = 0;
        for (Delivery delivery : broker.read()) {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                handle(delivery, new PostgresEmailLog(connection), sender);
                connection.commit();
            }
            // Acknowledged only after the commit. Killed before this line, the note stays pending with the
            // broker and is handed back after the restart - and the emails table, not the broker, decides
            // whether that means a second email.
            broker.acknowledge(delivery);
            handled++;
        }
        return handled;
    }

    private void run() {
        boolean failing = false;
        boolean ready = false;
        while (stopping.getCount() > 0) {
            int handled;
            try {
                if (!ready) {
                    broker.ensureGroup();
                    ready = true;
                }
                handled = passOnce();
            } catch (Exception error) {
                // The loop's boundary, as in the relay: said once, then tried again every second.
                if (!failing) System.out.println("Email service: " + OutboxRelay.describe(error) + " - trying again every second.");
                failing = true;
                ready = false;
                OutboxRelay.reconnectQuietly(broker);
                if (pause(1000)) return;
                continue;
            }
            if (failing) {
                System.out.println("Email service: reading again.");
                failing = false;
            }
            if (handled == 0 && pause(200)) return;
        }
    }

    // Waits, or less if the email service is told to stop. True when it should stop.
    private boolean pause(long milliseconds) {
        try {
            return stopping.await(milliseconds, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return true;
        }
    }

    // The emails table, on one transaction of the email service's own connection.
    public static class PostgresEmailLog implements EmailLog {
        private final Connection connection;

        public PostgresEmailLog(Connection connection) {
            this.connection = connection;
        }

        // The primary key answers: a row comes back only if this note id was not there yet.
        @Override
        public boolean record(long noteId, String reservationId) throws SQLException {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO emails (note_id, reservation_id) VALUES (?, ?) ON CONFLICT (note_id) DO NOTHING RETURNING note_id")) {
                insert.setLong(1, noteId);
                insert.setString(2, reservationId);
                try (ResultSet row = insert.executeQuery()) {
                    return row.next();
                }
            }
        }
    }
}
