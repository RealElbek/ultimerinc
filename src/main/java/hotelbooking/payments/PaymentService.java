package hotelbooking.payments;

import java.math.BigDecimal;

// Payments' public contract. P12b: a booking takes its deposit through it.
public interface PaymentService {
    // Takes the deposit for one reservation from the guest's account. Declined when the guest has no
    // account or not enough money in it; nothing is taken then.
    PaymentStatus takeDeposit(String reservationId, String guestEmail, BigDecimal amount);
}
