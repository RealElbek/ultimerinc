# P08 · Hotel booking: the free-room search cached in Redis (Java)

Extract the ZIP and open a terminal in the extracted folder. The project is the finished P08
app: the P07 API on http://localhost:5080 with GET /stats, a Redis cache for the free-room
search (cache-aside, TTL 30 seconds, a version raised by every booking and cancel) and a
measurement tool. docs/cache-experiment.md and docs/adr-002-cache-availability.md record the
measurements and the decision.

Start Docker Desktop first. Then, once (internet needed the first time):

```text
# nothing to type: Maven downloads Spring Boot on the first build (internet needed once)
```

Start PostgreSQL and Redis, run the checks, the demo and the race, start the API, and measure
from a second terminal:

```text
docker compose up -d
mvn -q test
mvn -q package
java -jar target/hotel-booking-1.0.jar --demo
java -jar target/hotel-booking-1.0.jar --race
mvn -q spring-boot:run            # the API on http://localhost:5080
java tools/Measure.java            # in a second terminal
```

The checks print:

```text
Tests run: 17, Failures: 0, Errors: 0, Skipped: 0
```

From an empty cache (docker compose exec cache redis-cli FLUSHALL) the measurement tool's last line is:

```text
GET /stats difference: {"searches":1000,"databaseQueries":2,"cacheHits":999,"cacheMisses":1}
```

On an empty database, a search, Maya's booking, a second search and Omar's booking answer:

```text
GET /rooms/availability?checkIn=2026-11-12&checkOut=2026-11-14
200 {"checkIn":"2026-11-12","checkOut":"2026-11-14","rooms":[{"number":"R7","type":"Standard"},{"number":"R8","type":"Deluxe"}],"next":null}

POST /reservations   {"guestName":"Maya","guestEmail":"maya@example.com","room":"R7","checkIn":"2026-11-12","checkOut":"2026-11-14"}
201 {"id":"R101","status":"Confirmed","notificationFailed":false}

GET /rooms/availability?checkIn=2026-11-12&checkOut=2026-11-14
200 {"checkIn":"2026-11-12","checkOut":"2026-11-14","rooms":[{"number":"R8","type":"Deluxe"}],"next":null}

POST /reservations   {"guestName":"Omar","guestEmail":"omar@example.com","room":"R7","checkIn":"2026-11-13","checkOut":"2026-11-15"}
409 {"title":"Unavailable","status":409,"detail":"The room is booked for at least one night of this stay."}
```

If port 5432 or 6379 is already taken on your laptop, change "5432:5432" or "6379:6379" in
docker-compose.yml to "15432:5432" or "16379:6379" and set HOTEL_DB_PORT=15432 or
HOTEL_REDIS_PORT=16379 before starting the app.
