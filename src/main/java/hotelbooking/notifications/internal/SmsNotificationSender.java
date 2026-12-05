package hotelbooking.notifications.internal;

import hotelbooking.notifications.Confirmation;
import hotelbooking.notifications.NotificationSender;

// Notifications' internal code. Simulated, like the email sender.
public class SmsNotificationSender implements NotificationSender {
    private int sent;

    public int sent() {
        return sent;
    }

    @Override
    public void sendConfirmation(Confirmation confirmation) {
        sent++;
    }
}
