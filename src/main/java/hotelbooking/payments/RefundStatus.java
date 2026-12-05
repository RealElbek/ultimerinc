package hotelbooking.payments;

public enum RefundStatus {
    REFUNDED,
    // The card company said no - the card is closed - and asking again will not change that.
    REFUSED,
    UNAVAILABLE
}
