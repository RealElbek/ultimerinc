package hotelbooking.notifications.internal;

import io.lettuce.core.RedisCommandExecutionException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;

// P12c Step 2: the message broker - Redis Streams, on the broker service in docker-compose.yml.
//
// A stream is a log with acknowledgements. Every note published stays in it; a reader is handed the notes
// it has not been handed yet; and a note handed over but never acknowledged is handed back when the same
// reader asks again from the start - which is what saves an email whose reader was killed.
//
// Publish, read and acknowledge, and nothing else: the only file that knows the broker is Redis.
public class RedisStreamBroker implements OutboxRelay.Publisher {
    public static final String STREAM = "notes";
    public static final String GROUP = "email";     // one group per kind of reader; today the email service is the only one
    public static final String CONSUMER = "hotel";  // a fixed name: after a restart this reader is handed back what it never acknowledged

    // One note as the broker handed it over. entryId is the broker's id for this copy: a note published
    // twice is two entries carrying the same note id.
    public record Delivery(String entryId, Note note) {}

    private final LettuceConnectionFactory connections;
    private final StringRedisTemplate redis;

    // connections is this broker's own connection to Redis, which Main sets up to fail fast.
    public RedisStreamBroker(LettuceConnectionFactory connections) {
        this.connections = connections;
        this.redis = new StringRedisTemplate(connections);
    }

    // XGROUP CREATE notes email 0 MKSTREAM. From id 0, so notes published before the email service first
    // started are read too; MKSTREAM (the true) makes the stream if nothing was published yet. The group
    // already being there is the normal case after the first start.
    public void ensureGroup() {
        try {
            redis.execute((RedisCallback<String>) connection -> connection.streamCommands()
                .xGroupCreate(STREAM.getBytes(StandardCharsets.UTF_8), GROUP, ReadOffset.from("0"), true));
        } catch (RedisSystemException error) {
            // Redis names its errors in the first word of the message: BUSYGROUP, the group is already there.
            Throwable answer = error.getCause();
            if (answer == null || !String.valueOf(answer.getMessage()).startsWith("BUSYGROUP")) throw error;
        }
    }

    // With appendfsync always, XADD answers only once the note is on the broker's disk.
    @Override
    public void publish(Note note) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("note", String.valueOf(note.id()));
        fields.put("event", note.event());
        fields.put("reservation", note.reservationId());
        fields.put("payload", note.payload());
        redis.opsForStream().add(MapRecord.create(STREAM, fields));
    }

    // This reader's own unacknowledged notes first (id 0), then new ones (">"). No BLOCK: the email service
    // asks again every 200 ms, which every course language can do the same way.
    public List<Delivery> read() {
        for (String start : List.of("0", ">")) {
            List<MapRecord<String, Object, Object>> entries = redis.opsForStream().read(Consumer.from(GROUP, CONSUMER),
                StreamReadOptions.empty().count(10), StreamOffset.create(STREAM, ReadOffset.from(start)));
            List<Delivery> deliveries = new ArrayList<>();
            for (MapRecord<String, Object, Object> entry : entries) {
                Map<Object, Object> fields = entry.getValue();
                // A pending entry that was deleted from the stream comes back with no fields: nothing to send.
                if (fields.isEmpty()) continue;
                deliveries.add(new Delivery(entry.getId().getValue(), new Note(Long.parseLong((String) fields.get("note")),
                    (String) fields.get("event"), (String) fields.get("reservation"), (String) fields.get("payload"))));
            }
            if (!deliveries.isEmpty()) return deliveries;
        }
        return List.of();
    }

    public void acknowledge(Delivery delivery) {
        redis.opsForStream().acknowledge(STREAM, GROUP, delivery.entryId());
    }

    // After any error: drop the connection, so the next command opens a new one - a broker that was
    // restarted is simply connected to afresh.
    @Override
    public void reconnect() {
        connections.resetConnection();
    }

    // Whether a failure means the broker could not be reached or did not answer in time, rather than the
    // broker answering with an error of its own (WRONGTYPE, NOGROUP), which is a real fault.
    //
    // Spring Data Redis names two cases itself: no connection, and no answer within the command timeout.
    // A command sent on a connection that has dropped is refused by Lettuce before it leaves ("Currently
    // not connected") and arrives wrapped in RedisSystemException - as does an error the broker answered
    // with, which is the one that carries Lettuce's RedisCommandExecutionException.
    public static boolean didNotAnswer(Throwable error) {
        if (error instanceof RedisConnectionFailureException || error instanceof QueryTimeoutException) return true;
        return error instanceof RedisSystemException && !(error.getCause() instanceof RedisCommandExecutionException);
    }
}
