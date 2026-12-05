package hotelbooking;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

// P12b Step 4: what two-phase commit costs on your laptop.
//
// The same small job - one row in the hotel database, one row in the payments database - done 200 times
// each way, on scratch tables of its own:
//
//   one after the other   INSERT, COMMIT in the hotel database; then INSERT, COMMIT in payments
//   two-phase commit      INSERT in both; PREPARE TRANSACTION in both; the decision row;
//                         COMMIT PREPARED in both
//
// The two ways take turns, so a laptop that slows down halfway slows both alike. The first 20 of each
// are a warm-up and are not counted. The scratch tables are dropped at the end; the hotel's own tables
// are never touched.
//
//   java -jar target/hotel-booking-1.0.jar --commit-cost   (HOTEL_DB_PORT and HOTEL_PAYMENTS_PORT if 5432 or 5434 is taken)
//
// It is a mode of the app rather than a file in tools/, because a lone .java file has no PostgreSQL
// driver and the app's jar has one.
final class CommitCost {
    static final int ROUNDS = 200;
    static final int WARM_UP = 20;

    // One way of doing the job, given both connections and the job's number.
    @FunctionalInterface
    interface Way {
        void run(Connection hotel, Connection payments, int job) throws SQLException;
    }

    private CommitCost() {
    }

    static Connection connect(String portVariable, String defaultPort, String database) throws SQLException {
        // Autocommit: every statement goes to the server as written, BEGIN and COMMIT included, so what
        // is timed is exactly the SQL below and nothing the driver adds.
        return DriverManager.getConnection("jdbc:postgresql://localhost:" + System.getenv().getOrDefault(portVariable, defaultPort)
            + "/" + database, "hotel", "hotel");
    }

    static void oneAfterTheOther(Connection hotel, Connection payments, int job) throws SQLException {
        execute(hotel, "BEGIN");
        execute(hotel, "INSERT INTO cost_bookings VALUES (?)", job);
        execute(hotel, "COMMIT");
        execute(payments, "BEGIN");
        execute(payments, "INSERT INTO cost_payments VALUES (?)", job);
        execute(payments, "COMMIT");
    }

    static void twoPhase(Connection hotel, Connection payments, int job) throws SQLException {
        execute(hotel, "BEGIN");
        execute(hotel, "INSERT INTO cost_bookings VALUES (?)", job);
        execute(hotel, "PREPARE TRANSACTION 'cost-booking-" + job + "'");
        execute(payments, "BEGIN");
        execute(payments, "INSERT INTO cost_payments VALUES (?)", job);
        execute(payments, "PREPARE TRANSACTION 'cost-payment-" + job + "'");
        execute(hotel, "INSERT INTO cost_decisions VALUES (?, 'commit')", job);
        execute(hotel, "COMMIT PREPARED 'cost-booking-" + job + "'");
        execute(payments, "COMMIT PREPARED 'cost-payment-" + job + "'");
    }

    // One statement, with the job's number as its parameter when it has one.
    static void execute(Connection connection, String sql, int... parameters) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < parameters.length; index++) {
                statement.setInt(index + 1, parameters[index]);
            }
            statement.execute();
        }
    }

    // A run that was stopped halfway can leave a promise behind, and a promise holds its table: the
    // DROP TABLE below would wait for it forever. Undo any the last run left.
    static void forgetOldRuns(Connection connection) throws SQLException {
        List<String> gids = new ArrayList<>();
        try (Statement select = connection.createStatement();
             ResultSet rows = select.executeQuery("SELECT gid FROM pg_prepared_xacts WHERE gid LIKE 'cost-%'")) {
            while (rows.next()) gids.add(rows.getString("gid"));
        }
        for (String gid : gids) execute(connection, "ROLLBACK PREPARED '" + gid + "'");
    }

    // The median and the 95th percentile: the time 190 of the 200 jobs stayed under.
    static double[] summary(List<Double> milliseconds) {
        List<Double> ordered = milliseconds.stream().sorted().toList();
        int middle = ordered.size() / 2;
        double median = (ordered.get(middle - 1) + ordered.get(middle)) / 2;
        return new double[] {median, ordered.get(ordered.size() * 95 / 100 - 1)};
    }

    static void run() throws SQLException {
        try (Connection hotel = connect("HOTEL_DB_PORT", "5432", "hotel");
             Connection payments = connect("HOTEL_PAYMENTS_PORT", "5434", "payments")) {
            forgetOldRuns(hotel);
            forgetOldRuns(payments);
            execute(hotel, "DROP TABLE IF EXISTS cost_bookings, cost_decisions");
            execute(hotel, "CREATE TABLE cost_bookings (id int PRIMARY KEY)");
            execute(hotel, "CREATE TABLE cost_decisions (id int PRIMARY KEY, decision text NOT NULL)");
            execute(payments, "DROP TABLE IF EXISTS cost_payments");
            execute(payments, "CREATE TABLE cost_payments (id int PRIMARY KEY)");

            Map<String, Way> ways = new LinkedHashMap<>();
            ways.put("one after the other", CommitCost::oneAfterTheOther);
            ways.put("two-phase commit", CommitCost::twoPhase);
            Map<String, List<Double>> timings = new LinkedHashMap<>();
            for (String name : ways.keySet()) timings.put(name, new ArrayList<>());
            int job = 0;
            for (int turn = 0; turn < WARM_UP + ROUNDS; turn++) {
                for (Map.Entry<String, Way> way : ways.entrySet()) {
                    job += 1;
                    long started = System.nanoTime();
                    way.getValue().run(hotel, payments, job);
                    if (turn >= WARM_UP) timings.get(way.getKey()).add((System.nanoTime() - started) / 1_000_000.0);
                }
            }

            execute(hotel, "DROP TABLE cost_bookings, cost_decisions");
            execute(payments, "DROP TABLE cost_payments");

            System.out.println("Booking and deposit, " + ROUNDS + " times each way, after " + WARM_UP + " to warm up:");
            Map<String, Double> medians = new LinkedHashMap<>();
            for (Map.Entry<String, List<Double>> timing : timings.entrySet()) {
                double[] medianAndSlow = summary(timing.getValue());
                medians.put(timing.getKey(), medianAndSlow[0]);
                // Locale.ROOT: a decimal point on every laptop, whatever its language.
                System.out.println(String.format(Locale.ROOT, "  %-20s  median %.1f ms   95th percentile %.1f ms",
                    timing.getKey(), medianAndSlow[0], medianAndSlow[1]));
            }
            double extra = medians.get("two-phase commit") - medians.get("one after the other");
            System.out.println(String.format(Locale.ROOT, "Two-phase commit adds %.1f ms to the median booking.", extra));
        }
    }
}
