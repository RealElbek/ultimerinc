// My improvement in P12: measures the replica lag instead of assuming it.
// For 20 bookings: POST the booking (it is written on the primary), then ask GET /reservations/{id}
// WITHOUT the hotel-wrote-at cookie (so the read goes to the replica) until it answers 200.
// The time between the 201 and the first 200 from the replica is the lag a guest on another device
// would see. docs/adr-006-read-replica.md chose a 5-second read-your-writes window; this shows how
// much room that window really has.
//
//   java tools/ReplicaLag.java
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class ReplicaLag {
    public static void main(String[] args) throws Exception {
        HttpClient client = HttpClient.newHttpClient(); // no cookie store: every read is "someone else"
        List<Double> lagsMs = new ArrayList<>();
        LocalDate first = LocalDate.of(2028, 3, 1);
        for (int i = 0; i < 20; i++) {
            LocalDate in = first.plusDays(2L * i);
            String body = "{\"guestName\":\"Ali\",\"guestEmail\":\"ali@example.com\",\"room\":\"R8\",\"checkIn\":\"" + in
                    + "\",\"checkOut\":\"" + in.plusDays(1) + "\"}";
            HttpResponse<String> booked = client.send(HttpRequest.newBuilder(URI.create("http://localhost:5080/reservations"))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                    HttpResponse.BodyHandlers.ofString());
            long writtenAt = System.nanoTime();
            if (booked.statusCode() != 201) { System.out.println("booking answered " + booked.statusCode() + " " + booked.body()); return; }
            String id = booked.body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
            HttpRequest read = HttpRequest.newBuilder(URI.create("http://localhost:5080/reservations/" + id)).build();
            while (true) {
                HttpResponse<String> answer = client.send(read, HttpResponse.BodyHandlers.ofString());
                if (answer.statusCode() == 200 && "replica".equals(answer.headers().firstValue("Hotel-Read-From").orElse(""))) break;
                if (System.nanoTime() - writtenAt > 10_000_000_000L) { System.out.println(id + ": not on the replica after 10 s"); return; }
            }
            lagsMs.add((System.nanoTime() - writtenAt) / 1e6);
        }
        Collections.sort(lagsMs);
        System.out.printf("Replica lag over %d bookings (write on primary -> first 200 from the replica):%n", lagsMs.size());
        System.out.printf("  median %.1f ms, 95th percentile %.1f ms, max %.1f ms%n",
                lagsMs.get(lagsMs.size() / 2), lagsMs.get((int) Math.ceil(lagsMs.size() * 0.95) - 1), lagsMs.get(lagsMs.size() - 1));
        System.out.printf("  the read-your-writes window is 5000 ms: %.0fx the worst lag measured here%n", 5000 / lagsMs.get(lagsMs.size() - 1));
    }
}
