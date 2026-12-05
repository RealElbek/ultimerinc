package hotelbooking.notifications;

// A sender that also publishes its counters, so the Api can read them without importing
// Notifications' internal code and the module boundary of L03 still holds.
public interface CountingNotificationSender extends NotificationSender {
    NotificationCounts counts();
}
