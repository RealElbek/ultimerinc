// P08 · Hotel booking: the P07 API with a Redis cache for the free-room search.
// P12: reads that may be a moment old go to a replica of PostgreSQL.
// P12c: the confirmation is a row in the booking's own transaction (the outbox); a relay publishes it to
// the broker and the email service sends it and records the note's id, so a repeat is skipped. A booking
// is a saga: hold the room, take the deposit from the card company, confirm - and make amends when a
// later step is refused.
// mvn -q spring-boot:run                              -> the API on http://localhost:5080 (first: docker compose up -d)
// java -jar target/hotel-booking-1.0.jar --demo       -> the P06 demo, with the data in lists (after mvn -q package)
// java -jar target/hotel-booking-1.0.jar --race       -> two guests book the same room at the same moment
// HOTEL_CRASH_BEFORE_MARK=1 stops the app after the relay has published a note and before it marks it
// sent (P12c Step 2).
// HOTEL_CRASH_AFTER_CHARGE=1 stops the app after the card company has taken a deposit and before the
// saga writes that down (P12c Step 4).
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
import hotelbooking.api.BookingSaga;
import hotelbooking.api.BookingSaga.HotelWork;
import hotelbooking.api.BookingSaga.SagaAnswer;
import hotelbooking.api.CountingReservationStore;
import hotelbooking.api.HotelApi;
import hotelbooking.api.InMemorySagaLog;
import hotelbooking.api.PostgresSagaLog;
import hotelbooking.api.ReadYourWrites;
import hotelbooking.api.ReadYourWrites.ReadAnswer;
import hotelbooking.api.ReadYourWrites.ReadFrom;
import hotelbooking.api.ReadYourWrites.ReadWork;
import hotelbooking.api.Stats;
import hotelbooking.notifications.NotificationCounts;
import hotelbooking.notifications.internal.EmailNotificationSender;
import hotelbooking.notifications.internal.EmailService;
import hotelbooking.notifications.internal.OutboxNotificationSender;
import hotelbooking.notifications.internal.OutboxRelay;
import hotelbooking.notifications.internal.RedisStreamBroker;
import hotelbooking.payments.internal.InMemoryCardCompany;
import hotelbooking.payments.internal.PostgresCardCompany;
import hotelbooking.reservations.BookingService;
import hotelbooking.reservations.DateRange;
import hotelbooking.reservations.Guest;
import hotelbooking.reservations.internal.InMemoryIdempotencyStore;
import hotelbooking.reservations.internal.InMemoryReservationStore;
import hotelbooking.reservations.internal.PostgresIdempotencyStore;
import hotelbooking.reservations.internal.PostgresReservationStore;
import hotelbooking.rooms.Room;
import hotelbooking.rooms.RoomCatalog;
import hotelbooking.rooms.internal.InMemoryFrontDesk;
import hotelbooking.rooms.internal.InMemoryRoomCatalog;
import hotelbooking.rooms.internal.PostgresFrontDesk;
import hotelbooking.rooms.internal.PostgresRoomCatalog;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.SocketOptions;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.PersistenceException;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientConfigurationBuilderCustomizer;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.support.TransactionTemplate;

// Spring Boot starts the web server and connects to PostgreSQL and Redis (application.properties);
// hotelApi below is the wiring that hands it the endpoints. P12 adds the replica, which Spring Boot
// does not know about: hotelApi connects to it itself - and P12c the card company and the broker.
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

    // The wiring for the web app. hotelUrl is the hotel database's address from application.properties, for
    // the relay's and the email service's own pools to it.
    @Bean
    HotelApi hotelApi(EntityManager db, TransactionTemplate transactions, StringRedisTemplate redis,
                      LettuceConnectionFactory cacheConnections, DataSource primary, EntityManagerFactory tables,
                      @Value("${spring.datasource.url}") String hotelUrl) {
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
        // P10: the mail server is slow, and the booking does not wait for it. HOTEL_EMAIL_SECONDS makes the
        // sender as slow as a real one. From P12c the email service calls it, not the booking.
        EmailNotificationSender email = new EmailNotificationSender(
                Double.parseDouble(System.getenv().getOrDefault("HOTEL_EMAIL_SECONDS", "0")));
        Stats stats = new Stats();
        // P12c: with no reconnecting of its own (failFastCache below), the cache's connection is checked before
        // each command and opened again if it died - so once a stopped cache is back, the next search or
        // booking finds it again.
        cacheConnections.setValidateConnection(true);
        try (RedisConnection connection = redis.getRequiredConnectionFactory().getConnection()) {
            connection.ping(); // stop here if Redis is not running
        }
        // My improvement: HOTEL_CACHE=off switches the cache off (see api/NoCache.java).
        boolean cacheOff = "off".equalsIgnoreCase(System.getenv("HOTEL_CACHE"));
        AvailabilityCache cache = new AvailabilityCache(cacheOff ? new hotelbooking.api.NoCache() : new AvailabilityCache.RedisKeyValueStore(redis));
        // Step 1 widens the gap between the check and the save, so the race happens on every run.
        int slowStepMs = (int) (Double.parseDouble(System.getenv().getOrDefault("HOTEL_SLOW_STEP", "0")) * 1000);

        // P12c Step 2: the relay and the email service, each on its own connections - one to the hotel
        // database, one to the broker - so neither ever waits for a connection a request is holding.
        int brokerPort = Integer.parseInt(System.getenv().getOrDefault("HOTEL_BROKER_PORT", "6380"));
        OutboxRelay relay = new OutboxRelay(loopPool("relay", hotelUrl), new RedisStreamBroker(brokerConnection(brokerPort)),
            Main::crashBeforeMark);
        EmailService emails = new EmailService(loopPool("email-service", hotelUrl),
            new RedisStreamBroker(brokerConnection(brokerPort)), email);

        // P12c Step 3: the card company's database. A stopped one must answer at once, so a booking is
        // refused in two seconds rather than hanging. The pool tests a connection that has sat unused for
        // more than half a second before handing it out, so a card company that was stopped and started
        // again is simply connected to afresh.
        HikariDataSource payments = pool("payments",
            "jdbc:postgresql://localhost:" + System.getenv().getOrDefault("HOTEL_PAYMENTS_PORT", "5434") + "/payments");
        payments.setConnectionTimeout(2000);
        PostgresCardCompany card = new PostgresCardCompany(payments);

        // P12c: one step of the saga is one hotel transaction - the reservations, the keys and saga_runs on
        // one EntityManager. It commits when work returns; an exception rolls everything back.
        BookingSaga.Hotel hotel = work -> transactions.executeWithoutResult(transaction -> {
            PostgresReservationStore store = new PostgresReservationStore(db, rooms);
            BookingService service = new BookingService(rooms, new CountingReservationStore(store, stats),
                new PostgresFrontDesk(db), new OutboxNotificationSender(db), slowStepMs);
            work.accept(new HotelWork(service, new PostgresIdempotencyStore(db), new PostgresSagaLog(db)));
            store.saveChanges();
        });
        // P12c: the search cache must not decide a booking. A cache that cannot be reached is said once per step
        // and skipped: the answer it could not clear expires by itself within 30 seconds. Only the cache client's
        // own failures are caught - Spring Data Redis reports them as these three.
        Runnable roomsChanged = () -> {
            try {
                cache.invalidate();
            } catch (RedisConnectionFailureException | QueryTimeoutException | RedisSystemException cacheFailure) {
                System.out.println("Search cache: not cleared - a search can be up to 30 seconds old.");
            }
        };
        BookingSaga saga = new BookingSaga(hotel, card, Main::crashAfterCharge, roomsChanged);

        // A cancel or a special request: one hotel transaction, committed when work returns. A request
        // that changed nothing commits nothing; an exception rolls it back.
        HotelApi.UnitOfWork unitOfWork = work -> transactions.execute(transaction -> {
            PostgresReservationStore store = new PostgresReservationStore(db, rooms);
            ResponseEntity<?> answer = work.apply(new BookingService(rooms, new CountingReservationStore(store, stats),
                new PostgresFrontDesk(db), new OutboxNotificationSender(db)), new PostgresIdempotencyStore(db));
            store.saveChanges();
            return answer;
        });
        // P12: one read, on one database: a connection from its pool, and a Hibernate session on that
        // connection that knows the same tables. No transaction and nothing to save: a read changes
        // nothing.
        SessionFactory sessions = tables.unwrap(SessionFactory.class);
        BiFunction<DataSource, Function<BookingService, ResponseEntity<?>>, ResponseEntity<?>> readOn = (database, work) -> {
            Connection connection = DataSourceUtils.getConnection(database);
            try (Session session = sessions.withOptions().connection(connection).openSession()) {
                PostgresReservationStore store = new PostgresReservationStore(session, rooms);
                return work.apply(new BookingService(rooms, new CountingReservationStore(store, stats),
                    new PostgresFrontDesk(session), new OutboxNotificationSender(session)));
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

        // P12c Step 4: before the app takes a single request, every booking a crash left halfway is carried
        // on from what saga_runs says - the same code a request runs, so a resumed charge is the same charge.
        // Spring Boot opens the port only once every bean is made, this one included.
        for (BookingSaga.Resumed run : saga.resumeUnfinished()) {
            System.out.println("Recovery: " + run.reservationId() + " was " + run.found().text() + ", now " + run.ended().text() + ".");
        }

        relay.start();
        emails.start();
        // Nothing to drain any more: what is owed is in the outbox, and survives the stop.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            relay.stop();
            emails.stop();
        }));

        // P12c: the queue in memory is gone, so its four counters on GET /stats stay 0 (deprecated in the
        // contract). The emails table is the record of what was sent now.
        return new HotelApi(rooms, saga, unitOfWork, reads, ownWrites, stats, cache, () -> new NotificationCounts(0, 0, 0, 0));
    }

    // P12b: a pool that connects only when it is first asked for a connection, and keeps no spare ones
    // (minimumIdle 0), for the reason the replica's pool gives.
    static HikariDataSource pool(String name, String url) {
        HikariDataSource pool = new HikariDataSource();
        pool.setPoolName(name);
        pool.setJdbcUrl(url);
        pool.setUsername("hotel");
        pool.setPassword("hotel");
        pool.setMinimumIdle(0);
        return pool;
    }

    // P12c: the relay's or the email service's own pool - one hotel connection that nothing else uses.
    // While the database is down the pool gives up after two seconds, so the loop hears of it. A connection
    // that broke when the database restarted is thrown away when it fails, and one that sat unused for more
    // than half a second is tested before it is handed out.
    static HikariDataSource loopPool(String name, String url) {
        HikariDataSource pool = pool(name, url);
        pool.setMaximumPoolSize(1);
        pool.setConnectionTimeout(2000);
        return pool;
    }

    // P12c: how the broker's and the search cache's connections fail fast. No retries inside the Redis
    // client, and two-second limits to connect and to answer a command. Left to itself Lettuce reconnects on
    // its own and keeps commands in a queue while it is disconnected; with autoReconnect off and
    // REJECT_COMMANDS, a command sent then fails at once instead.
    static final Duration REDIS_COMMAND_TIMEOUT = Duration.ofSeconds(2);

    static ClientOptions failFastOptions() {
        return ClientOptions.builder()
            .autoReconnect(false)
            .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
            .socketOptions(SocketOptions.builder().connectTimeout(Duration.ofSeconds(2)).build())
            .build();
    }

    // P12c: the search cache's connection - the one Spring Boot makes from application.properties - fails
    // fast too, so a booking never waits long for the search cache.
    @Bean
    LettuceClientConfigurationBuilderCustomizer failFastCache() {
        return client -> client.commandTimeout(REDIS_COMMAND_TIMEOUT).clientOptions(failFastOptions());
    }

    // P12c Step 2: a connection to the broker of its own, which fails fast: a broker that is down shows up in
    // the relay's and the email service's own loops, which say so once and try every second.
    static LettuceConnectionFactory brokerConnection(int port) {
        LettuceClientConfiguration failFast = LettuceClientConfiguration.builder()
            .commandTimeout(REDIS_COMMAND_TIMEOUT)
            .clientOptions(failFastOptions())
            .build();
        LettuceConnectionFactory connections = new LettuceConnectionFactory(new RedisStandaloneConfiguration("localhost", port), failFast);
        // Made by hand rather than by Spring, so it is started by hand. It connects on the first command,
        // not now, so the app starts even while the broker is down.
        connections.afterPropertiesSet();
        connections.start();
        return connections;
    }

    // Step 2: the relay dies after the broker has the note and before the outbox says so. Runtime.halt stops
    // the JVM at once, the way a crash does: no shutdown hook runs, nothing unwinds, nothing is sent.
    static void crashBeforeMark(long noteId) {
        if ("1".equals(System.getenv("HOTEL_CRASH_BEFORE_MARK"))) {
            System.out.println("HOTEL_CRASH_BEFORE_MARK: note " + noteId + " is published and not marked sent - stopping now.");
            System.out.flush();
            Runtime.getRuntime().halt(1);
        }
    }

    // Step 4: the card company has taken the money, and the saga has not written it down yet.
    static void crashAfterCharge(String chargeRequest) {
        if ("1".equals(System.getenv("HOTEL_CRASH_AFTER_CHARGE"))) {
            System.out.println("HOTEL_CRASH_AFTER_CHARGE: " + chargeRequest
                + " is charged and the run still says room_reserved - stopping now.");
            System.out.flush();
            Runtime.getRuntime().halt(1);
        }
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

    // P12c: the same saga on lists and maps. Nothing is a transaction in memory, so the work simply runs;
    // the demo and the race have no crash to recover from.
    static BookingSaga inMemorySaga(BookingService service) {
        InMemoryIdempotencyStore keys = new InMemoryIdempotencyStore();
        InMemorySagaLog runs = new InMemorySagaLog();
        InMemoryCardCompany card = new InMemoryCardCompany(InMemoryCardCompany.STARTING_BALANCES);
        return new BookingSaga(work -> work.accept(new HotelWork(service, keys, runs)), card);
    }

    static void runDemo() {
        InMemoryReservationStore store = new InMemoryReservationStore();
        EmailNotificationSender email = new EmailNotificationSender();
        BookingService service = new BookingService(CATALOG.all(), store, new InMemoryFrontDesk(), email);
        BookingSaga saga = inMemorySaga(service);

        System.out.println("Free rooms 12-14 Nov: " + names(service.findFreeRooms(nov(12, 14))));
        System.out.println("Maya books R7 12-14 Nov: " + saga.book(MAYA, R7, nov(12, 14)));
        System.out.println("Omar books R7 13-15 Nov: " + saga.book(OMAR, R7, nov(13, 15)));
        System.out.println("Nora books R7 14-16 Nov: " + saga.book(NORA, R7, nov(14, 16)));
        System.out.println("Omar books R8 15-15 Nov: " + saga.book(OMAR, R8, nov(15, 15)));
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
        BookingService service = new BookingService(CATALOG.all(), store, new InMemoryFrontDesk(),
            new EmailNotificationSender(), 500);
        BookingSaga saga = inMemorySaga(service);
        DateRange stay = nov(12, 14);
        SagaAnswer[] results = new SagaAnswer[2];

        System.out.println("Maya and Omar both book R7 for 12-14 Nov at the same moment...");
        Thread mayaRequest = new Thread(() -> results[0] = saga.book(MAYA, R7, stay));
        Thread omarRequest = new Thread(() -> results[1] = saga.book(OMAR, R7, stay));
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
