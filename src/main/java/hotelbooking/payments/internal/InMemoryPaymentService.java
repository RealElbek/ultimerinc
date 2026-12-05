package hotelbooking.payments.internal;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import hotelbooking.payments.PaymentService;
import hotelbooking.payments.PaymentStatus;

// P12b: the payments database in a map, for the demo, the race and the tests.
//
// It has no transactions, like InMemoryReservationStore: a deposit taken for a booking that the
// store then refuses stays taken here. In PostgreSQL the unit of work rolls the two back together.
public class InMemoryPaymentService implements PaymentService {
    // P12b: the four guests' accounts, as db/payments.sql creates them in the payments database.
    public static final Map<String, BigDecimal> STARTING_BALANCES = Map.of(
        "maya@example.com", BigDecimal.valueOf(500),
        "omar@example.com", BigDecimal.valueOf(500),
        "nora@example.com", BigDecimal.valueOf(500),
        "ali@example.com", BigDecimal.valueOf(100));

    private final Map<String, BigDecimal> balances;
    private final Map<String, BigDecimal> taken = new LinkedHashMap<>(); // reservation id -> the deposit taken for it

    public InMemoryPaymentService(Map<String, BigDecimal> balances) {
        this.balances = new HashMap<>(balances);
    }

    // synchronized: Spring Boot answers several requests at once, and this map is the whole
    // payments database here. Checking a balance and taking from it happen under one lock.
    @Override
    public synchronized PaymentStatus takeDeposit(String reservationId, String guestEmail, BigDecimal amount) {
        BigDecimal balance = balances.get(guestEmail);
        if (balance == null || balance.compareTo(amount) < 0) return PaymentStatus.DECLINED;
        balances.put(guestEmail, balance.subtract(amount));
        taken.put(reservationId, amount);
        return PaymentStatus.PAID;
    }

    // What each guest has now.
    public synchronized Map<String, BigDecimal> balances() {
        return Map.copyOf(balances);
    }

    // The deposits taken, by reservation id.
    public synchronized Map<String, BigDecimal> taken() {
        return Map.copyOf(taken);
    }
}
