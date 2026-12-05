// P08 · Hotel booking: the P07 API with a Redis cache for the free-room search.
// P12: reads that may be a moment old go to a replica of PostgreSQL.
// mvn -q spring-boot:run                              -> the API on http://localhost:5080 (first: docker compose up -d)
// java -jar target/hotel-booking-1.0.jar --demo       -> the P06 demo, with the data in lists (after mvn -q package)
// java -jar target/hotel-booking-1.0.jar --race       -> two guests book the same room at the same moment
package hotelbooking;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import com.zaxxer.hikari.HikariDataSource;
import hotelbooking.api.AvailabilityCache;
import hotelbooking.api.CountingReservationStore;
import hotelbooking.api.HotelApi;
import hotelbooking.api.ReadYourWrites;
import hotelbooking.api.ReadYourWrites.ReadAnswer;
import hotelbooking.api.ReadYourWrites.ReadFrom;
import hotelbooking.api.ReadYourWrites.ReadWork;
import hotelbooking.api.Stats;
import hotelbooking.notifications.internal.EmailNotificationSender;
import hotelbooking.notifications.internal.QueuedNotificationSender;
import hotelbooking.reservations.BookingResult;
import hotelbooking.reservations.BookingService;
import hotelbooking.reservations.DateRange;
import hotelbooking.reservations.Guest;
import hotelbooking.reservations.internal.InMemoryReservationStore;
import hotelbooking.reservations.internal.PostgresIdempotencyStore;
import hotelbooking.reservations.internal.PostgresReservationStore;
import hotelbooking.rooms.Room;
import hotelbooking.rooms.RoomCatalog;
import hotelbooking.rooms.internal.InMemoryRoomCatalog;
import hotelbooking.rooms.internal.PostgresRoomCatalog;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.PersistenceException;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.support.TransactionTemplate;

// Spring Boot starts the web server and connects to PostgreSQL and Redis (application.properties);
// hotelApi below is the wiring that hands it the endpoints. P12 adds the replica, which Spring Boot
// does not know about: hotelApi connects to it itself.
@SpringBootConfiguration
@EnableAutoConfiguration
public class Main {
    static final Room R7 = new Room("R7", "Standard");
    static final Room R8 = new Room("R8", "Deluxe");
    static final Guest MAYA = new Guest("Maya", "maya@example.com");
    static final Guest OMAR = new Guest("Omar", "omar@example.com");
    static final Guest NORA = new Guest("Nora", "nora@example.com");

    // The wiring: the only app class that names the internal classes of the modules.
    static final RoomCatalog CATALOG = new InMemoryRoomCatalog(List.of(R7, R8));

    public static void main(String[] args) throws InterruptedException {
        if (List.of(args).contains("--race")) runRace();
        else if (List.of(args).contains("--demo")) runDemo();
        else SpringApplication.run(Main.class, args);
    }

    // The wiring for the web app.
    @Bean
    HotelApi hotelApi(EntityManager db, TransactionTemplate transactions, StringRedisTemplate redis,
                      DataSource primary, EntityManagerFactory tables) {
        List<Room> rooms = new PostgresRoomCatalog(db).all();
        // P12: the same tables on the replica (HOTEL_REPLICA_PORT only if 5433 is taken). A pool made
        // here rather than a second DataSource @Bean, because Spring Boot sets up the primary's only
        // while no other DataSource bean exists. It connects on the first read, not now, so the app
        // starts even while the replica is down.
        HikariDataSource replica = new HikariDataSource();
        replica.setPoolName("replica");
        replica.setJdbcUrl("jdbc:postgresql://localhost:" + System.getenv().getOrDefault("HOTEL_REPLICA_PORT", "5433") + "/hotel");
        replica.setUsername("hotel");
        replica.setPassword("hotel");
        // A stopped replica must cost a reader one second before the primary answers, not the
        // thirty a pool waits by default. And the pool keeps no spare connections: one that must
        // keep a minimum goes on reconnecting in the background while the replica is down, waiting
        // longer after each failure, and can still be waiting when the replica is back.
        replica.setConnectionTimeout(1000);
        replica.setMinimumIdle(0);
        // P12: how long a guest's own reads stay on the primary after she writes. It must be far longer
        // than the lag you measured in Step 2; HOTEL_READ_YOUR_WRITES_SECONDS changes it.
        ReadYourWrites ownWrites = new ReadYourWrites(Clock.systemUTC(),
                Duration.ofSeconds(Integer.parseInt(System.getenv().getOrDefault("HOTEL_READ_YOUR_WRITES_SECONDS", "5"))));
        // P10: the mail server is slow, and the booking no longer waits for it.
        // HOTEL_EMAIL_SECONDS makes the sender as slow as a real one; the queue is what keeps that
        // out of the request.
        EmailNotificationSender email = new EmailNotificationSender(
                Double.parseDouble(System.getenv().getOrDefault("HOTEL_EMAIL_SECONDS", "0")));
        QueuedNotificationSender notifications = new QueuedNotificationSender(email,
                Integer.parseInt(System.getenv().getOrDefault("HOTEL_QUEUE_CAPACITY", "10")),
                Integer.parseInt(System.getenv().getOrDefault("HOTEL_WORKERS", "1")));
        // P10 Step 6: drain the queue before the worker stops, so a polite shutdown owes nobody an
        // email. Nothing here helps with kill -9: see docs/queue-trace.md.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("Draining the notification queue...");
            notifications.close(true);
            System.out.println("Notification worker stopped. " + notifications.counts());
        }));
        Stats stats = new Stats();
        try (RedisConnection connection = redis.getRequiredConnectionFactory().getConnection()) {
            connection.ping(); // stop here if Redis is not running
        }
        // My improvement: HOTEL_CACHE=off switches the cache off (see api/NoCache.java).
        boolean cacheOff = "off".equalsIgnoreCase(System.getenv("HOTEL_CACHE"));
        AvailabilityCache cache = new AvailabilityCache(cacheOff ? new hotelbooking.api.NoCache() : new AvailabilityCache.RedisKeyValueStore(redis));
        // Step 1 widens the gap between the check and the save, so the race happens on every run.
        int slowStepMs = (int) (Double.parseDouble(System.getenv().getOrDefault("HOTEL_SLOW_STEP", "0")) * 1000);
        // One request: a fresh store in its own transaction, counted for GET /stats; save what changed
        // at the end. P11 shares that transaction - one connection - between the reservations and
        // the idempotency keys, and commits only when the request succeeded, so a refused booking
        // leaves no key behind, and a crash midway leaves neither the key nor the booking.
        HotelApi.UnitOfWork unitOfWork = work -> transactions.execute(transaction -> {
            PostgresReservationStore store = new PostgresReservationStore(db, rooms);
            PostgresIdempotencyStore keys = new PostgresIdempotencyStore(db);
            var result = work.apply(new BookingService(rooms, new CountingReservationStore(store, stats), notifications, slowStepMs), keys);
            if (!result.getStatusCode().is2xxSuccessful()) {
                // A refused booking, a key reused on a different request, a reservation that is not
                // there: nothing this request did may be kept. Roll back.
                transaction.setRollbackOnly();
                return result;
            }
            store.saveChanges();
            return result;
        });
        // P12: one read, on one database: a connection from its pool, and a Hibernate session on that
        // connection that knows the same tables. No transaction and nothing to save: a read changes
        // nothing.
        SessionFactory sessions = tables.unwrap(SessionFactory.class);
        BiFunction<DataSource, Function<BookingService, ResponseEntity<?>>, ResponseEntity<?>> readOn = (database, work) -> {
            Connection connection = DataSourceUtils.getConnection(database);
            try (Session session = sessions.withOptions().connection(connection).openSession()) {
                PostgresReservationStore store = new PostgresReservationStore(session, rooms);
                return work.apply(new BookingService(rooms, new CountingReservationStore(store, stats), notifications));
            } finally {
                DataSourceUtils.releaseConnection(connection, database);
            }
        };
        // The database the API asked for. If the replica fails to answer - stopped, restarting,
        // refusing connections - the read is asked again on the primary, which always has the answer, and
        // Hotel-Read-From says so.
        ReadWork reads = (wanted, work) -> {
            if (wanted == ReadFrom.REPLICA) {
                try {
                    return new ReadAnswer(readOn.apply(replica, work), ReadFrom.REPLICA);
                } catch (DataAccessException | PersistenceException error) {
                    if (!cameFromPostgres(error)) throw error;
                    System.out.println("The replica did not answer ("
                        + NestedExceptionUtils.getMostSpecificCause(error).getMessage() + "); reading from the primary.");
                }
            }
            return new ReadAnswer(readOn.apply(primary, work), ReadFrom.PRIMARY);
        };
        return new HotelApi(rooms, unitOfWork, reads, ownWrites, stats, cache, notifications);
    }

    // P12: whether a failure came from talking to PostgreSQL. Spring and Hibernate wrap the driver's
    // SQLException (failing to get a connection, a query on a connection that died), so the whole
    // chain is searched. Anything else - Redis failing inside the search is a DataAccessException
    // too - is not the replica's fault and is not caught.
    static boolean cameFromPostgres(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException) return true;
        }
        return false;
    }

    static void runDemo() {
        InMemoryReservationStore store = new InMemoryReservationStore();
        EmailNotificationSender email = new EmailNotificationSender();
        BookingService service = new BookingService(CATALOG.all(), store, email);

        System.out.println("Free rooms 12-14 Nov: " + names(service.findFreeRooms(nov(12, 14))));
        System.out.println("Maya books R7 12-14 Nov: " + service.reserve(MAYA, R7, nov(12, 14)));
        System.out.println("Omar books R7 13-15 Nov: " + service.reserve(OMAR, R7, nov(13, 15)));
        System.out.println("Nora books R7 14-16 Nov: " + service.reserve(NORA, R7, nov(14, 16)));
        System.out.println("Omar books R8 15-15 Nov: " + service.reserve(OMAR, R8, nov(15, 15)));
        System.out.println("Free rooms 12-14 Nov: " + names(service.findFreeRooms(nov(12, 14))));
        System.out.println("Maya cancels R101: " + boolText(service.cancel("R101")));
        System.out.println("Free rooms 12-14 Nov: " + names(service.findFreeRooms(nov(12, 14))));
        System.out.println("Confirmation emails sent: " + email.sent());
        // My improvement: the View use case (R5).
        System.out.println("View R101: " + service.view("R101"));
    }

    static void runRace() throws InterruptedException {
        InMemoryReservationStore store = new InMemoryReservationStore();
        // Each request now spends half a second between checking and saving.
        BookingService service = new BookingService(CATALOG.all(), store, new EmailNotificationSender(), 500);
        DateRange stay = nov(12, 14);
        BookingResult[] results = new BookingResult[2];

        System.out.println("Maya and Omar both book R7 for 12-14 Nov at the same moment...");
        Thread mayaRequest = new Thread(() -> results[0] = service.reserve(MAYA, R7, stay));
        Thread omarRequest = new Thread(() -> results[1] = service.reserve(OMAR, R7, stay));
        mayaRequest.start();
        Thread.sleep(100); // Omar clicks a moment after Maya
        omarRequest.start();
        mayaRequest.join();
        omarRequest.join();

        System.out.println("Maya: " + results[0]);
        System.out.println("Omar: " + results[1]);
        int confirmed = store.countConfirmed(R7, stay);
        System.out.println("Confirmed reservations for R7 on 12-14 Nov: " + confirmed);
        System.out.println(confirmed > 1
            ? "Double booking! Both requests checked before either one saved."
            : "Only one guest has R7.");
    }

    static DateRange nov(int checkIn, int checkOut) {
        return new DateRange(LocalDate.of(2026, 11, checkIn), LocalDate.of(2026, 11, checkOut));
    }

    static String names(List<Room> rooms) {
        return rooms.stream().map(Room::number).collect(Collectors.joining(", "));
    }

    // Java prints booleans as true/false; the course output says True, so the demo spells it out.
    static String boolText(boolean value) {
        return value ? "True" : "False";
    }
}
