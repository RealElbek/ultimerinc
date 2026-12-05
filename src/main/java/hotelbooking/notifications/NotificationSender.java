package hotelbooking.notifications;

// Notifications' public contract: "tell the guest". How the message travels is its own business.
// P06: it now takes a Confirmation, not the Reservation class from another module.
public interface NotificationSender {
    void sendConfirmation(Confirmation confirmation);
}
