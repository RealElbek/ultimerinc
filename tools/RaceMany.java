// My improvement in P09: checks quality scenario S2 exactly as written in docs/quality-scenarios.md:
// "100 pairs of guests book the same room and nights at the same moment -> exactly one Confirmed
//  reservation per pair; 0 double bookings".
// The course's RaceHttp sends one pair. This sends 100 pairs (200 requests) all at once; each pair
// asks for R7 for its own two nights in 2027, so pairs never compete with each other, only within.
//
//   java tools/RaceMany.java            (start the app with HOTEL_SLOW_STEP=0.2 so every pair hits the gap)
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

public class RaceMany {
    static final int PAIRS = 100;
    static final HttpClient CLIENT = HttpClient.newHttpClient();

    static CompletableFuture<Integer> book(String guest, LocalDate in) {
        String body = "{\"guestName\":\"" + guest + "\",\"guestEmail\":\"" + guest.toLowerCase() + "@example.com\",\"room\":\"R7\","
                + "\"checkIn\":\"" + in + "\",\"checkOut\":\"" + in.plusDays(2) + "\"}";
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:5080/reservations"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return CLIENT.sendAsync(request, HttpResponse.BodyHandlers.discarding()).thenApply(HttpResponse::statusCode);
    }

    public static void main(String[] args) {
        LocalDate first = LocalDate.of(2027, 1, 1);
        List<CompletableFuture<Integer>[]> pairs = new ArrayList<>();
        long start = System.nanoTime();
        for (int i = 0; i < PAIRS; i++) {
            LocalDate in = first.plusDays(2L * i); // pair i: nights i*2 and i*2+1, no overlap with other pairs
            @SuppressWarnings("unchecked")
            CompletableFuture<Integer>[] pair = new CompletableFuture[] {book("Maya", in), book("Omar", in)};
            pairs.add(pair);
        }
        int correct = 0, doubleBooked = 0, neither = 0, other = 0;
        for (CompletableFuture<Integer>[] pair : pairs) {
            int a = pair[0].join(), b = pair[1].join();
            int created = (a == 201 ? 1 : 0) + (b == 201 ? 1 : 0);
            int refused = (a == 409 ? 1 : 0) + (b == 409 ? 1 : 0);
            if (created == 1 && refused == 1) correct++;
            else if (created == 2) doubleBooked++;
            else if (created == 0) neither++;
            else other++;
        }
        System.out.printf("%d pairs (%d requests) sent at the same moment in %.1f s%n", PAIRS, PAIRS * 2, (System.nanoTime() - start) / 1e9);
        System.out.println("pairs with exactly one 201 and one 409: " + correct);
        System.out.println("pairs double-booked (two 201):          " + doubleBooked);
        System.out.println("pairs with no booking:                   " + neither);
        System.out.println("other answers:                           " + other);
        System.out.println(doubleBooked == 0 && correct == PAIRS ? "S2 MET: 0 double bookings in 100 pairs." : "S2 NOT MET.");
    }
}
