package hotelbooking.payments;

// Payments' own status (P05 "same word, different meaning": not the reservation's status).
public enum PaymentStatus {
    PAID,
    DECLINED,
    // P12b: the payments database did not answer, so nothing is known about the money.
    UNAVAILABLE
}
