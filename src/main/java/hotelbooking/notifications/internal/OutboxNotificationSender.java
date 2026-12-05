package hotelbooking.notifications.internal;

import hotelbooking.notifications.Confirmation;
import hotelbooking.notifications.NotificationSender;
import jakarta.persistence.EntityManager;
import java.sql.PreparedStatement;
import org.hibernate.Session;

// P12c Step 2: the outbox. The note that somebody still has to be told is written in the booking's own
// transaction, and a relay publishes it to the broker - first publish, then mark it sent.
//
// This class keeps the NotificationSender promise by writing a row, not by sending anything. It writes on
// the EntityManager it is given - the booking's own transaction - so the note and the booking commit
// together or not at all. There is no try/catch here on purpose: a note that cannot be written must fail
// the booking, or the booking would commit with nothing remembering that an email is owed.
public class OutboxNotificationSender implements NotificationSender {
    public static final String CONFIRMED_EVENT = "BookingConfirmed";

    private final EntityManager db;

    public OutboxNotificationSender(EntityManager db) {
        this.db = db;
    }

    @Override
    public void sendConfirmation(Confirmation confirmation) {
        String payload = new Note.Payload(confirmation.reservationId(), confirmation.guestEmail(), confirmation.roomNumber(),
            confirmation.checkIn().toString(), confirmation.checkOut().toString()).toJson();
        // Plain JDBC on the transaction's own connection, as the Reservations stores write theirs.
        db.unwrap(Session.class).doWork(connection -> {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO outbox (event, reservation_id, payload) VALUES (?, ?, CAST(? AS jsonb))")) {
                insert.setString(1, CONFIRMED_EVENT);
                insert.setString(2, confirmation.reservationId());
                insert.setString(3, payload);
                insert.executeUpdate();
            }
        });
    }
}
