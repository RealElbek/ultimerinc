// My improvement in P12b: the recovery step that the practice does by hand, as a tool.
//
// After the coordinator crashes between the two phases, both databases hold a PREPARED transaction
// ("booking-R105" in hotel, "payment-R105" in payments) that keeps its locks until someone finishes
// it. The rule from docs/two-databases.md:
//   - the decisions table says commit  -> COMMIT PREPARED on BOTH databases (never the other way round)
//   - no decision was written          -> the coordinator never decided, so nobody was promised
//                                          anything: ROLLBACK PREPARED on both ("presumed abort")
// Without --apply it only prints the plan, so a person can read it first.
//
//   java -cp <postgresql.jar> tools/RecoverPrepared.java           print the plan
//   java -cp <postgresql.jar> tools/RecoverPrepared.java --apply   carry it out
// (HOTEL_DB_PORT / HOTEL_PAYMENTS_PORT if 5432 / 5434 are taken)
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public class RecoverPrepared {
    static Connection connect(String portVariable, String defaultPort, String database) throws Exception {
        String port = System.getenv().getOrDefault(portVariable, defaultPort);
        return DriverManager.getConnection("jdbc:postgresql://localhost:" + port + "/" + database, "hotel", "hotel");
    }

    static List<String> prepared(Connection db) throws Exception {
        List<String> gids = new ArrayList<>();
        try (Statement s = db.createStatement(); ResultSet r = s.executeQuery("SELECT gid FROM pg_prepared_xacts ORDER BY gid")) {
            while (r.next()) gids.add(r.getString(1));
        }
        return gids;
    }

    public static void main(String[] args) throws Exception {
        boolean apply = List.of(args).contains("--apply");
        try (Connection hotel = connect("HOTEL_DB_PORT", "5432", "hotel");
             Connection payments = connect("HOTEL_PAYMENTS_PORT", "5434", "payments")) {
            Map<String, String> decisions = new TreeMap<>();
            try (Statement s = hotel.createStatement(); ResultSet r = s.executeQuery("SELECT reservation_id, decision FROM decisions")) {
                while (r.next()) decisions.put(r.getString(1), r.getString(2));
            }
            Map<String, Connection> byGid = new TreeMap<>();
            for (String gid : prepared(hotel)) byGid.put(gid, hotel);
            for (String gid : prepared(payments)) byGid.put(gid, payments);
            if (byGid.isEmpty()) {
                System.out.println("Nothing is left prepared on hotel or payments. Nothing to recover.");
                return;
            }
            for (Map.Entry<String, Connection> entry : byGid.entrySet()) {
                String gid = entry.getKey();
                String reservationId = gid.substring(gid.indexOf('-') + 1); // booking-R105 -> R105
                String decision = decisions.get(reservationId);
                String action = "commit".equals(decision) ? "COMMIT PREPARED" : "ROLLBACK PREPARED";
                String database = entry.getValue() == hotel ? "hotel" : "payments";
                System.out.printf("%-14s on %-8s decision=%-6s -> %s '%s'%n", gid, database, decision == null ? "none" : decision, action, gid);
                if (apply) {
                    try (Statement s = entry.getValue().createStatement()) {
                        s.execute(action + " '" + gid + "'");
                    }
                }
            }
            System.out.println(apply ? "Done: " + byGid.size() + " prepared transaction(s) finished." : "Plan only. Run again with --apply to carry it out.");
        }
    }
}
