# P12 · Hotel booking: a read replica, and a guest who always sees her own booking (Java)

Extract the ZIP and open a terminal in the extracted folder. The project is the finished P12 app:
the P11 app with a second PostgreSQL - a streaming replica - in docker-compose.yml. Reads that may
be a moment old (a search that misses the cache, GET /reservations/{id}) go to the replica. For five
seconds after a client books or cancels, the cookie hotel-wrote-at sends that client's reads to the
primary, so a guest always sees her own change. Every read says which database answered in the
Hotel-Read-From header. docs/adr-006-read-replica.md records the decision.

Start Docker Desktop first. Then, once (internet needed the first time):

```text
# nothing to type: Maven downloads Spring Boot on the first build (internet needed once)
```

Start the primary, the replica and Redis, run the checks, the demo and the race, then start the API:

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
Tests run: 30, Failures: 0, Errors: 0, Skipped: 0
```

Check the replica is streaming:

```text
docker compose exec db psql -U hotel -d hotel -c "SELECT client_addr, state, sync_state FROM pg_stat_replication;"
 client_addr |   state   | sync_state
-------------+-----------+------------
 172.21.0.4  | streaming | async
(1 row)

docker compose exec replica psql -U hotel -d hotel -c "SELECT pg_is_in_recovery();"
 pg_is_in_recovery
-------------------
 t
(1 row)

docker compose exec replica psql -U hotel -d hotel -c "INSERT INTO rooms VALUES ('R9', 'Suite');"
ERROR:  cannot execute INSERT in a read-only transaction
```

Pause the replica, then book and read, with and without the cookie:

```text
docker compose exec replica psql -U hotel -d hotel -c "SELECT pg_wal_replay_pause();"

curl.exe -i -c docs/cookies.txt -X POST http://localhost:5080/reservations -H "Content-Type: application/json" --data "@docs/requests/maya-r8.json"
HTTP/1.1 201 Created
Set-Cookie: hotel-wrote-at=1795759499758; max-age=5; path=/; samesite=lax; httponly

{"id":"R102","status":"Confirmed","notificationFailed":false}

# Maya's refresh: curl sends the cookie back, as her browser would
curl.exe -i -b docs/cookies.txt http://localhost:5080/reservations/R102
HTTP/1.1 200 OK
Hotel-Read-From: primary

{"id":"R102","room":"R8","checkIn":"2026-11-12","checkOut":"2026-11-14","status":"Confirmed"}

# Anybody else - or Maya on her laptop: no cookie
curl.exe -i http://localhost:5080/reservations/R102
HTTP/1.1 404 Not Found
Hotel-Read-From: replica

{"title":"NotFound","status":404,"detail":"There is no reservation R102."}

# Maya again, six seconds later: the cookie has expired
curl.exe -i -b docs/cookies.txt http://localhost:5080/reservations/R102
HTTP/1.1 404 Not Found
Hotel-Read-From: replica

docker compose exec replica psql -U hotel -d hotel -c "SELECT pg_wal_replay_resume();"
```

If port 5432, 5433 or 6379 is already taken on your laptop, change "5432:5432", "5433:5432" or
"6379:6379" in docker-compose.yml to "15432:5432", "15433:5432" or "16379:6379" and set
HOTEL_DB_PORT=15432, HOTEL_REPLICA_PORT=15433 or HOTEL_REDIS_PORT=16379 before starting the app.
