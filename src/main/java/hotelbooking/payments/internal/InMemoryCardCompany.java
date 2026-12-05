package hotelbooking.payments.internal;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import hotelbooking.payments.CardCompany;
import hotelbooking.payments.ChargeStatus;
import hotelbooking.payments.RefundStatus;

// P12c: the card company in a map, for the demo, the race and the tests. Same answers as
// PostgresCardCompany: one decision per request id, a refund of nothing voids the charge id.
public class InMemoryCardCompany implements CardCompany {
    // The guests' accounts, as db/payments.sql creates them.
    public static final Map<String, BigDecimal> STARTING_BALANCES = Map.of(
        "maya@example.com", BigDecimal.valueOf(500),
        "omar@example.com", BigDecimal.valueOf(500),
        "nora@example.com", BigDecimal.valueOf(500),
        "ali@example.com", BigDecimal.valueOf(100));

    // One row of the card company's charges table: what it decided for one request id. kind is the
    // table's own word - charge, declined, refund or void.
    public record Decision(String kind, BigDecimal amount) {}

    private final Map<String, BigDecimal> balances;
    private final Set<String> closed = new HashSet<>();
    private final Map<String, Decision> charges = new LinkedHashMap<>(); // request id -> what was decided
    private final List<String> calls = new ArrayList<>();                 // every call, in order: what a test reads

    public InMemoryCardCompany(Map<String, BigDecimal> balances) {
        this.balances = new HashMap<>(balances);
    }

    // synchronized: Spring Boot answers several requests at once, and these maps are the whole card
    // company here. Deciding and recording happen under one lock.
    @Override
    public synchronized ChargeStatus charge(String requestId, String reservationId, String guestEmail, BigDecimal amount) {
        calls.add("charge " + requestId);
        Decision decided = charges.get(requestId);
        if (decided != null) {
            return decided.kind().equals("charge") ? ChargeStatus.CHARGED : ChargeStatus.DECLINED;
        }
        BigDecimal balance = balances.get(guestEmail);
        if (balance == null || balance.compareTo(amount) < 0 || closed.contains(guestEmail)) {
            charges.put(requestId, new Decision("declined", BigDecimal.ZERO));
            return ChargeStatus.DECLINED;
        }
        balances.put(guestEmail, balance.subtract(amount));
        charges.put(requestId, new Decision("charge", amount));
        return ChargeStatus.CHARGED;
    }

    @Override
    public synchronized RefundStatus refund(String requestId, String chargeRequest, String reservationId, String guestEmail,
                                            BigDecimal amount) {
        calls.add("refund " + requestId);
        Decision charged = charges.get(chargeRequest);
        if (charged == null) {
            charges.put(chargeRequest, new Decision("void", BigDecimal.ZERO));
            return RefundStatus.REFUNDED;
        }
        if (!charged.kind().equals("charge") || charges.containsKey(requestId)) {
            return RefundStatus.REFUNDED;
        }
        if (closed.contains(guestEmail)) {
            return RefundStatus.REFUSED;
        }
        balances.merge(guestEmail, amount, BigDecimal::add);
        charges.put(requestId, new Decision("refund", amount));
        return RefundStatus.REFUNDED;
    }

    // P12c Step 4: the guest closes the card. From now on it takes nothing and gives nothing back.
    public synchronized void close(String guestEmail) {
        closed.add(guestEmail);
    }

    // What each guest has now.
    public synchronized Map<String, BigDecimal> balances() {
        return Map.copyOf(balances);
    }

    // What was decided, by request id.
    public synchronized Map<String, Decision> charges() {
        return Map.copyOf(charges);
    }

    // Every call, in the order it arrived.
    public synchronized List<String> calls() {
        return List.copyOf(calls);
    }
}
