package hotelbooking.notifications.internal;

import hotelbooking.notifications.Confirmation;
import java.time.LocalDate;
import tools.jackson.databind.json.JsonMapper;

// P12c Step 2: one row of the outbox - what happened, and what the email service needs to write about it.
//
// payload is the JSON text exactly as PostgreSQL stores it, and travels through the broker unchanged.
public record Note(long id, String event, String reservationId, String payload) {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    // The payload's five fields, as OutboxNotificationSender writes them.
    record Payload(String reservationId, String guestEmail, String room, String checkIn, String checkOut) {
        // The JSON text the outbox row holds.
        String toJson() {
            return JSON.writeValueAsString(this);
        }
    }

    public Confirmation confirmation() {
        Payload fields = JSON.readValue(payload, Payload.class);
        return new Confirmation(reservationId, fields.guestEmail(), fields.room(),
            LocalDate.parse(fields.checkIn()), LocalDate.parse(fields.checkOut()));
    }
}
