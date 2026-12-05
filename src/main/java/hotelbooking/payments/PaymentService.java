package hotelbooking.payments;

import java.math.BigDecimal;

// Payments' public contract (P05 border "Reservations -> Payments: take a deposit").
// Booking does not call it yet: the booking saga uses it later in the course.
// BigDecimal, not double: money must never have rounding errors.
public interface PaymentService {
    PaymentStatus takeDeposit(String reservationId, BigDecimal amount);
}
