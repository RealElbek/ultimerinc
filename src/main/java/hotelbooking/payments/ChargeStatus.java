package hotelbooking.payments;

public enum ChargeStatus {
    CHARGED,
    DECLINED,
    // The card company did not answer: nothing is known about the money.
    UNAVAILABLE
}
