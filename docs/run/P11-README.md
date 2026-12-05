# P11 · Hotel booking: a booking that is safe to retry (Java)

Extract the ZIP and open a terminal in the extracted folder. The project is the finished P11 app:
the P10 app with `POST /reservations` made safe to retry. A client sends an `Idempotency-Key`
header; the server claims the key in the same transaction as the booking, answers a repeat with the
booking it already made, and answers the same key on a different request with 422.
`docs/adr-005-idempotent-booking.md` records the decision, what it costs and what it does not cover.

Start Docker Desktop first. Then, once (internet needed the first time):

```text
# nothing to type: Maven downloads Spring Boot on the first build (internet needed once)
```

Start PostgreSQL and Redis, run the checks, the demo and the race, then start the API:

```text
docker compose up -d
mvn -q test
mvn -q package
java -jar target/hotel-booking-1.0.jar --demo
java -jar target/hotel-booking-1.0.jar --race
mvn -q spring-boot:run            # the API on http://localhost:5080
```

The checks print:

```text
Tests run: 26, Failures: 0, Errors: 0, Skipped: 0
```

In a second terminal, send the same booking twice with the same key:

```text
curl.exe -i -X POST http://localhost:5080/reservations -H "Content-Type: application/json" -H "Idempotency-Key: k-7f3a" --data-binary "@requests/maya-r7.json"
curl.exe -i -X POST http://localhost:5080/reservations -H "Content-Type: application/json" -H "Idempotency-Key: k-7f3a" --data-binary "@requests/maya-r7.json"
```

The request:

```text
POST /reservations
Idempotency-Key: k-7f3a
Content-Type: application/json

{"guestName":"Maya","guestEmail":"maya@example.com","room":"R7","checkIn":"2026-11-12","checkOut":"2026-11-14"}
```

The first answer, and the retry's:

```text
HTTP/1.1 201 Created
Content-Type: application/json

{"id":"R101","status":"Confirmed","notificationFailed":false}

HTTP/1.1 201 Created
Content-Type: application/json

{"id":"R101","status":"Confirmed","notificationFailed":false}

# The same answer, byte for byte. One reservation exists.
```

The same key on a different room answers 422:

```text
curl.exe -i -X POST http://localhost:5080/reservations -H "Content-Type: application/json" -H "Idempotency-Key: k-7f3a" --data-binary "@requests/maya-r8.json"
```

with:

```text
HTTP/1.1 422 Unprocessable Content
Content-Type: application/problem+json

{"title":"IdempotencyKeyReused","status":422,
 "detail":"This key was used for a different request."}
```

A request without the header behaves exactly as in P10, so older clients keep working.

If port 5432 or 6379 is already taken on your laptop, change "5432:5432" or "6379:6379" in
docker-compose.yml to "15432:5432" or "16379:6379" and set HOTEL_DB_PORT=15432 or
HOTEL_REDIS_PORT=16379 before starting the app.
