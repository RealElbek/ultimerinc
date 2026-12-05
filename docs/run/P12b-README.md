# P12b · Hotel booking: a deposit in a second database, committed with two-phase commit (Java)

Extract the ZIP and open a terminal in the extracted folder. The project is the finished P12b app: the
P12 app with a second PostgreSQL - the payments database - in docker-compose.yml. A booking takes a
deposit of 120 EUR a night from the guest's account there, and the booking and the deposit commit
together or not at all: the app asks both databases to PREPARE TRANSACTION, writes its decision in the
decisions table, then sends COMMIT PREPARED to both. docs/adr-007-two-phase-commit.md records the
decision; docs/two-databases.md and docs/two-phase-cost.md are what the practice found.

Start Docker Desktop first. Then, once (internet needed the first time):

```text
# nothing to type: Maven downloads Spring Boot on the first build (internet needed once)
```

Start the hotel database, its replica, the payments database and Redis, run the checks, the demo and
the race, then start the API:

```text
docker compose up -d --wait
mvn -q test
mvn -q package
java -jar target/hotel-booking-1.0.jar --demo
java -jar target/hotel-booking-1.0.jar --race
mvn -q spring-boot:run            # the API on http://localhost:5080
```

The checks print:

```text
Tests run: 34, Failures: 0, Errors: 0, Skipped: 0
```

Check that every server allows prepared transactions:

```text
docker compose exec db psql -U hotel -d hotel -c "SHOW max_prepared_transactions;"
 max_prepared_transactions
---------------------------
 10
(1 row)

docker compose exec replica psql -U hotel -d hotel -c "SHOW max_prepared_transactions;"
 max_prepared_transactions
---------------------------
 10
(1 row)

docker compose exec payments psql -U hotel -d payments -c "SHOW max_prepared_transactions;"
 max_prepared_transactions
---------------------------
 10
(1 row)
```

Measure what two-phase commit costs (your numbers will differ):

```text
mvn -q package
java -jar target/hotel-booking-1.0.jar --commit-cost
Booking and deposit, 200 times each way, after 20 to warm up:
  one after the other   median 5.2 ms   95th percentile 5.8 ms
  two-phase commit      median 12.8 ms   95th percentile 13.8 ms
Two-phase commit adds 7.6 ms to the median booking.
```

Kill the coordinator between the phases - the app stops after writing its decision - then finish what
it left by hand, from the decisions table:

```text
$env:HOTEL_CRASH_BETWEEN_PHASES = "1"; mvn -q spring-boot:run

curl.exe -i -X POST http://localhost:5080/reservations -H "Content-Type: application/json" --data "@docs/requests/maya-r7.json"
curl: (56) Recv failure: Connection was reset

# ...and in the app's terminal, its last line:
HOTEL_CRASH_BETWEEN_PHASES: booking-R105 and payment-R105 are prepared and the decision is written; stopping before either database is told.

-- Terminal 2 (hotel): what did the coordinator decide?
SELECT reservation_id, decision FROM decisions ORDER BY reservation_id;
 reservation_id | decision
----------------+----------
 R101           | commit
 R104           | commit
 R105           | commit
 R902           | commit
(4 rows)

-- R105 says commit, so finish both - never the other way round.
COMMIT PREPARED 'booking-R105';
COMMIT PREPARED

-- Terminal 3 (payments):
COMMIT PREPARED 'payment-R105';
COMMIT PREPARED
```

Before you finish, nothing may be left prepared: `SELECT count(*) FROM pg_prepared_xacts` must be 0 on
the hotel database and on payments. If repeating the steps has used up the guests' money:

```text
docker compose exec payments psql -U hotel -d payments -c "UPDATE accounts SET balance = CASE guest_email WHEN 'ali@example.com' THEN 100 ELSE 500 END; DELETE FROM payments;"
```

If port 5432, 5433, 5434 or 6379 is already taken on your laptop, change "5432:5432", "5433:5432",
"5434:5432" or "6379:6379" in docker-compose.yml to "15432:5432", "15433:5432", "15434:5432" or
"16379:6379" and set HOTEL_DB_PORT=15432, HOTEL_REPLICA_PORT=15433, HOTEL_PAYMENTS_PORT=15434 or
HOTEL_REDIS_PORT=16379 before starting the app.
