# P12c · Hotel booking: an outbox, a saga, and a clash you can see (Java)

Extract the ZIP and open a terminal in the extracted folder. The project is the finished P12c app: a
booking's confirmation is a row in the booking's own transaction (the outbox), published by a relay to a
broker - a second Redis in docker-compose.yml - and sent once by the email service. A booking is a saga:
hold the room, take the deposit (120 EUR a night) from the card company, confirm - and when a later step
is refused, let the room go and refund the money. A special request carries a version vector, so two
edits made without seeing each other are both kept. docs/adr-008-sagas-and-one-database.md records the
decisions; docs/outbox-trace.md, docs/saga-trace.md and docs/clash-report.md are what the practice found.

Start Docker Desktop first. Then, once (internet needed the first time):

```text
# nothing to type: Maven downloads Spring Boot on the first build (internet needed once)
```

Start the hotel database, its replica, the card company's database, the cache and the broker, run the
checks, the demo and the race, then start the API:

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
Tests run: 48, Failures: 0, Errors: 0, Skipped: 0
```

The broker answers:

```text
docker compose up -d --wait
docker compose exec broker redis-cli ping
PONG
```

Kill the relay after it publishes a note and before it marks it sent, then start the app normally: the
note goes out twice and one email is sent.

```text
$env:HOTEL_CRASH_BEFORE_MARK = "1"; mvn -q spring-boot:run

curl.exe -i -X POST http://localhost:5080/reservations -H "Content-Type: application/json" --data "@docs/requests/nora-r7.json"
HTTP/1.1 201 Created

{"id":"R102","status":"Confirmed","notificationFailed":false}

# the app's terminal, its last line
HOTEL_CRASH_BEFORE_MARK: note 9002 is published and not marked sent - stopping now.

-- the hotel database
SELECT id, event, reservation_id, sent FROM outbox ORDER BY id;
  id  |      event       | reservation_id | sent
------+------------------+----------------+------
 9001 | BookingConfirmed | R101           | t
 9002 | BookingConfirmed | R102           | f
(2 rows)

Remove-Item Env:HOTEL_EMAIL_SECONDS -ErrorAction SilentlyContinue; Remove-Item Env:HOTEL_CRASH_BEFORE_MARK -ErrorAction SilentlyContinue; Remove-Item Env:HOTEL_CRASH_AFTER_CHARGE -ErrorAction SilentlyContinue; mvn -q spring-boot:run

# start the app again, normally - its terminal:
Email for R102 sent (note 9002).
Note 9002 again: already handled, no second email.

-- the hotel database
SELECT id, sent FROM outbox ORDER BY id;
  id  | sent
------+------
 9001 | t
 9002 | t
(2 rows)

SELECT note_id, reservation_id FROM emails ORDER BY note_id;
 note_id | reservation_id
---------+----------------
    9001 | R101
    9002 | R102
(2 rows)

docker compose exec broker redis-cli XLEN notes
(integer) 3

docker compose exec broker redis-cli XPENDING notes email
1) (integer) 0
```

Kill the app after the card company has taken a deposit, take R8 out of service and close the guest's
card, then start the app normally: the saga carries the booking on, charges nothing twice, and the refund
it owes lands in the in-tray.

```text
$env:HOTEL_CRASH_AFTER_CHARGE = "1"; mvn -q spring-boot:run

curl.exe -i -X POST http://localhost:5080/reservations -H "Content-Type: application/json" --data "@docs/requests/nora-r8.json"
curl: (56) Recv failure: Connection was reset

# the app's terminal, its last line
HOTEL_CRASH_AFTER_CHARGE: c-R103 is charged and the run still says room_reserved - stopping now.

-- the hotel database: the front desk takes R8 out of service
UPDATE rooms SET in_service = false WHERE number = 'R8';
UPDATE 1

-- the payments database: Nora's card is closed
UPDATE accounts SET closed = true WHERE guest_email = 'nora@example.com';
UPDATE 1

Remove-Item Env:HOTEL_EMAIL_SECONDS -ErrorAction SilentlyContinue; Remove-Item Env:HOTEL_CRASH_BEFORE_MARK -ErrorAction SilentlyContinue; Remove-Item Env:HOTEL_CRASH_AFTER_CHARGE -ErrorAction SilentlyContinue; mvn -q spring-boot:run

# start the app again, normally - its first line after starting:
Recovery: R103 was room_reserved, now stuck.

-- the hotel database
SELECT reservation_id, state, outcome, note FROM saga_runs WHERE reservation_id = 'R103';
 reservation_id | state |    outcome    |                   note
----------------+-------+---------------+-------------------------------------------
 R103           | stuck | RoomWithdrawn | refund r-R103 refused: the card is closed
(1 row)

SELECT id, status FROM reservations WHERE id = 'R103';
  id  |  status
------+-----------
 R103 | Cancelled
(1 row)

-- the payments database
SELECT request_id, kind, amount FROM charges WHERE reservation_id = 'R103';
 request_id |  kind  | amount
------------+--------+--------
 c-R103     | charge | 240.00
(1 row)

SELECT guest_email, balance, closed FROM accounts WHERE guest_email = 'nora@example.com';
   guest_email    | balance | closed
------------------+---------+--------
 nora@example.com |  260.00 | t
(1 row)

SELECT reservation_id, state, outcome, note FROM saga_runs
WHERE state NOT IN ('done', 'compensated') ORDER BY reservation_id;
 reservation_id | state |    outcome    |                   note
----------------+-------+---------------+-------------------------------------------
 R103           | stuck | RoomWithdrawn | refund r-R103 refused: the card is closed
(1 row)
```

Three edits of a special request, based on different versions:

```text
curl.exe -i -X PUT http://localhost:5080/reservations/R101/special-request -H "Content-Type: application/json" --data "@docs/requests/maya-late-checkout.json"
HTTP/1.1 200 OK

{"id":"R101","specialRequest":"late checkout","version":{"A":1}}

curl.exe -i -X PUT http://localhost:5080/reservations/R101/special-request -H "Content-Type: application/json" --data "@docs/requests/maya-early-check-in.json"
HTTP/1.1 409 Conflict

{"title":"VersionStale","status":409,"detail":"Your copy is older than the reservation's: read it again, then make your change."}

curl.exe -i -X PUT http://localhost:5080/reservations/R101/special-request -H "Content-Type: application/json" --data "@docs/requests/front-desk-extra-bed.json"
HTTP/1.1 409 Conflict

{"title":"EditClash","status":409,"detail":"This change and the reservation's were made without seeing each other. Both are kept; the front desk will decide."}
```

If port 5432, 5433, 5434, 6379 or 6380 is already taken on your laptop, change "5432:5432", "5433:5432",
"5434:5432", "6379:6379" or "6380:6379" in docker-compose.yml to "15432:5432", "15433:5432", "15434:5432",
"16379:6379" or "16380:6379" and set HOTEL_DB_PORT=15432, HOTEL_REPLICA_PORT=15433, HOTEL_PAYMENTS_PORT=15434,
HOTEL_REDIS_PORT=16379 or HOTEL_BROKER_PORT=16380 before starting the app.
