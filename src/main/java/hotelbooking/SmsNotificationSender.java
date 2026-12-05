package hotelbooking;

// Step 7: SMS added WITHOUT changing BookingService - proof the interface works.
// Simulated, like the email sender.
public class SmsNotificationSender implements NotificationSender {
    private int sent;

    public int sent() {
        return sent;
    }

    @Override
    public void sendConfirmation(Reservation reservation) {
        sent++;
    }
}
