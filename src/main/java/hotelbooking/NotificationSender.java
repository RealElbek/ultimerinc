package hotelbooking;

// What BookingService needs: "tell the guest". How the message travels (email, SMS, ...) is not its business.
// SOLID "O" (Open/Closed): a new channel is a new class, BookingService stays closed for changes.
public interface NotificationSender {
    void sendConfirmation(Reservation reservation);
}
