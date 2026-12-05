# P10 · Hotel booking: confirmations sent from a bounded queue (Java)

Extract the ZIP and open a terminal in the extracted folder. The project is the finished P10 app:
the P09 app with the confirmation email taken out of the request and put on a bounded queue drained
by a background worker. A booking now answers in milliseconds even when the mail server takes a
second, and when the queue is full a confirmation is refused and counted rather than waited for.

`docs/queue-trace.md` has the measurements and what the design still loses;
`docs/adr-004-notification-concurrency.md` records the concurrency model and the five that were
rejected.

Start Docker Desktop first. Then, once (internet needed the first time):

```text
# nothing to type: Maven downloads Spring Boot on the first build (internet needed once)
```

Start PostgreSQL and Redis, run the checks, the demo and the race, then start the API with a
deliberately slow confirmation sender and send it a burst from a second terminal:

```text
docker compose up -d
mvn -q test
mvn -q package
java -jar target/hotel-booking-1.0.jar --demo
java -jar target/hotel-booking-1.0.jar --race
$env:HOTEL_EMAIL_SECONDS = "1"; mvn -q spring-boot:run            # the API on http://localhost:5080
java tools/Burst.java            # in a second terminal
```

The checks print:

```text
Tests run: 22, Failures: 0, Errors: 0, Skipped: 0
```

With `HOTEL_EMAIL_SECONDS=1` and the default queue of 10, a burst of 30 bookings gives:

```text
Sending 30 bookings, one after another...

Accepted: 30
Rejected: 0
Slowest booking: 47 ms
Total: 0.1 s

GET /stats
{"notificationsAccepted":11,"notificationsRejected":19,"notificationsCompleted":0,"notificationsQueued":10}

Read the two lines together. Every booking was accepted - all 30 guests have their rooms - and
19 confirmation emails were refused on purpose, because the queue was full. The booking and the
email now succeed and fail separately, which is the whole point.
```

and once the worker has caught up:

```text
GET /stats, eleven seconds later
{"notificationsAccepted":11,"notificationsRejected":19,"notificationsCompleted":11,"notificationsQueued":0}

accepted 11 = completed 11 + queued 0. Everything the queue took, it finished.
```

The exact split depends on how fast the burst arrives compared with the worker.
Over HTTP the burst takes about 0.1 s, long enough for the worker to take one job and free a slot,
so it is 11 and 19. Driven in-process, the burst is over in under a millisecond and the worker has
not moved, so it is 10 and 20. Do not memorise either number. Three things are always true:

  1. queued never goes above the bound. That is what "bounded" means.
  2. every booking succeeds. A refused email is not a refused room.
  3. accepted = completed + queued + whatever is in flight. A worker part-way through sending a
     job has taken it off the queue and not finished it, so at most one job per worker sits in
     neither number. Once nothing is in flight the two sides balance exactly, and if they still
     do not, work was lost.

Stopping the app politely drains the queue first:

```text
Stopping the app with 10 confirmations accepted and 3 sent so far...

Draining the notification queue: 7 to go
Notification worker stopped.

accepted=10  completed=10  queued=0
Nobody was owed an email.
```

The queue is in memory. A clean shutdown loses nothing; a killed process loses whatever was queued,
and nothing records it. The durable answer is a transactional outbox, which P17 builds - the last
section of `docs/queue-trace.md` says so plainly.

`HOTEL_QUEUE_CAPACITY` and `HOTEL_WORKERS` change the bound and the worker count; the bound
decides what is accepted and the workers decide how fast it is finished.

If port 5432 or 6379 is already taken on your laptop, change "5432:5432" or "6379:6379" in
docker-compose.yml to "15432:5432" or "16379:6379" and set HOTEL_DB_PORT=15432 or
HOTEL_REDIS_PORT=16379 before starting the app.
