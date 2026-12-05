// My improvement in P11: a "retry storm". A phone on a bad network, or a client that retries
// without jitter, can send the SAME booking with the SAME Idempotency-Key many times at the same
// moment. The course tests repeat a key one request after another; this sends 20 copies at once to
// the real app and PostgreSQL. Correct behaviour: every answer is the same reservation id (or a
// 409 while the first is still in progress), and exactly ONE reservation is created.
//
//   java tools/RetryStorm.java
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;

public class RetryStorm {
    public static void main(String[] args) {
        String key = "storm-" + System.currentTimeMillis();
        String body = """
            {"guestName":"Nora","guestEmail":"nora@example.com","room":"R8","checkIn":"2026-12-20","checkOut":"2026-12-23"}""";
        HttpClient client = HttpClient.newHttpClient();
        List<CompletableFuture<HttpResponse<String>>> answers = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:5080/reservations"))
                    .header("Content-Type", "application/json").header("Idempotency-Key", key)
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            answers.add(client.sendAsync(request, HttpResponse.BodyHandlers.ofString()));
        }
        Map<String, Integer> seen = new TreeMap<>();
        for (CompletableFuture<HttpResponse<String>> answer : answers) {
            HttpResponse<String> response = answer.join();
            seen.merge(response.statusCode() + " " + response.body(), 1, Integer::sum);
        }
        System.out.println("20 copies of one booking, Idempotency-Key: " + key + ", sent at the same moment");
        seen.forEach((answer, count) -> System.out.println(count + " x " + answer));
        long ids = seen.keySet().stream().filter(a -> a.startsWith("201")).map(a -> a.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1")).distinct().count();
        System.out.println(ids == 1 ? "CORRECT: every successful answer names the same single reservation." : "WRONG: " + ids + " different reservations were created.");
    }
}
