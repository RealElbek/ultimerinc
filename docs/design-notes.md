# P03 design notes

## Why design before code
Low-level design decides which classes the program has, what data each class keeps and what it can do, and which class calls which — before we write code. That way a rule like "no two guests on one night" lives in one place (`DateRange.overlaps`) instead of being copied into the website and the reception screen.

## Where the methods live
- `cancel()` lives in **Reservation**, because cancelling only changes the reservation's own status, and only the reservation knows its status.
- `hasOverlap()` lives in **ReservationStore**, because only the store can see all the reservations at once.

## Activity traces
- **Omar, R7, 13–15 Nov** (Maya has 12–14): Check-out after check-in? Yes. A Confirmed booking shares a night? Yes, the 13th. → ends at "Unavailable · save nothing".
- **Nora, R7, 14–16 Nov**: Check-out after check-in? Yes. A Confirmed booking shares a night? No (Maya leaves on the 14th). → Save as Confirmed → send email → "Accepted R102".
- **Omar, R8, 15–15 Nov**: Check-out after check-in? No. → ends at "InvalidDates · save nothing". The second diamond is never reached.

## Prediction
Nora gets **Accepted R102**: her first night is the 14th, and Maya's last night is the 13th, so they share no night. Omar's refused request saved nothing, so the next id is R102. ✅ Correct.

## The race
Prediction: R7 will have **2** Confirmed reservations, because both requests check before either one saves.

What happened: Both Maya's and Omar's requests called `hasOverlap` while the store was still empty, so both got `false` and both were saved — a double booking. The problem is the gap between `store.hasOverlap(room, stay)` and `store.save(reservation)` in `reserve()`: another request can change the store in between (check-then-act race condition). P09 will fix it in the database.

# P04 design notes

## Refactoring
Refactoring means changing the structure of the code without changing what it does. Before I moved anything, I locked the behaviour with 6 tests that pass on the P03 code; after every small move I ran them again. If a test goes red, the last move was wrong.

## What our code breaks
- **D – Dependency Inversion:** BookingService created/used the concrete `ReservationStore` (a list) and `EmailSender`. A high-level rule ("book a room") depended on low-level details (a list, email).
- **O – Open/Closed:** adding SMS meant opening BookingService and editing its constructor and `reserve()`.
- **S – Single Responsibility:** the whole program lived in one file; one class was both the demo and the entry point for all classes.
- Consequence: we could not test "email fails" because tests always went through the real EmailSender.

The fix: two interfaces (`ReservationStore`, `NotificationSender`), constructor injection, one class per file, and `Main` as the only place that chooses the real classes.

## Proof
- Tests: 8 course tests + 2 of my own pass (see `proof/P04-output.txt`).
- Demo: the same nine lines as P03.
- Race: still "Double booking!" — refactoring does not change behaviour, so it also does not fix bugs. P09 fixes the race.
- R6: a sender that throws does not lose the booking. SMS was added without touching BookingService.

# P06 design notes

## Lock the behaviour
Before moving anything I ran the P04 tests, the demo and the race: 10 tests green, the same nine lines, still "Double booking!". These are the safety net for the move.

## Module folders
Four packages, one per P05 context: `rooms`, `reservations`, `payments`, `notifications`. Each has a public part (classes directly in the package) and an `internal` package that other modules must not use.

## Notifications gets its own message
`NotificationSender` now takes a `Confirmation` (the 5 fields of the P05 event ReservationConfirmed) instead of `Reservation`. So Notifications no longer depends on Reservations — the P05 context map arrow only goes one way.

## Wiring
`Main` is the only app class that names internal classes (`InMemoryRoomCatalog`, `InMemoryReservationStore`, `EmailNotificationSender`). Tests may name them too.

## Architecture tests
Three borders: (1) reservations uses only public contracts; (2) rooms depends on no other module; (3) payments and notifications never depend on reservations. I added a 4th ArchUnit rule (only Main may use `rooms.internal`) and an `ImportBorderTests` class that checks the 3 borders by reading import lines.

## Break it on purpose
I added `import hotelbooking.notifications.internal.EmailNotificationSender;` to BookingService. The check went red and named the file and the import. I removed the line and it went green again (see proof/P06-output.txt).

## Prove and decide
Same tests, same nine demo lines, race still there. Decision written in docs/adr-001-modular-monolith.md.

# P07 design notes

## Where the API lives
`api/HotelApi` sits outside the four modules and uses only their public contracts. It translates HTTP → `BookingService` calls → HTTP. `Main` is still the only place that picks the real classes (now `PostgresReservationStore` and `PostgresRoomCatalog`).

## One request = one transaction
`HotelApi.UnitOfWork` runs one request's work inside a `TransactionTemplate`, with a fresh store, and calls `saveChanges()` at the end. Either all of a request's changes are saved or none.

## Why BookingService did not change
It depends on the `ReservationStore` interface (P04). The PostgreSQL store keeps the same promise as the list.

## What is still wrong
The race: `hasOverlap` then `save` is still check-then-act. Two requests (or two copies of the app) can both see "free". P09.

# P08 design notes
- **Cache-aside, TTL 30 s, version key.** Search reads Redis first; a miss reads PostgreSQL and stores "R7,R8". Book/cancel raise `availability:version`, which is part of every key.
- **Stale result**: without invalidation, a search within 30 s of Maya's booking still showed R7. Harmless for the rule (booking reads PostgreSQL → 409) but confusing for guests. Invalidation fixes it.
- **Measured** (my Mac): queries 2,000 → 2, p95 8.2 → 5.4 ms. Decision in ADR-002.

# P09 design notes
## The race, again
Before: both requests ran `hasOverlap` (false), then both `save`. The gap is between those two calls in `BookingService.reserve`.
## Fix
The rule moved into PostgreSQL: `EXCLUDE USING gist (room WITH =, daterange(check_in, check_out, '[)') WITH &&) WHERE (status = 'Confirmed')`. The second INSERT fails; the store turns it into `OverlapRejectedException`; the service answers Unavailable (409).
## Why not a Java lock?
It works for one process only. Proven: two instances (5080, 5081) — the database still refused the second booking.
## Measured
100 pairs at once → 0 double bookings (S2 met).

# P10 design notes
- The booking used to wait for the email (1 s each). Now `QueuedNotificationSender` puts the `Confirmation` on an `ArrayBlockingQueue(10)` with `offer` and returns at once; a worker thread sends it.
- Full queue → the email is refused and counted (`notificationsRejected`), the booking still succeeds.
- Measured: 30 bookings, slowest 291 ms, 11 emails accepted / 19 refused with 1 worker; 14 / 16 with 4 workers.
- Open risk: queued emails die with the process (fixed by the outbox in P12c).

# P11 design notes
- The key is the primary key of `idempotency_keys`, claimed in the same transaction as the booking, so a retry (even 20 at once) can never make a second reservation.
- Same key + different body → 422; refused booking → key released.
- Retry helper: backoff 100 ms doubling to 3.2 s, full jitter, hard deadline.

# P12 design notes
- Writes → primary; reads that may be a moment old → replica. After a write, the `hotel-wrote-at` cookie routes that guest's reads to the primary for 5 s.
- Proven with replay paused: guest with cookie → 200 (primary), others → 404 (replica).
- Measured lag: median 4.1 ms, max 8.1 ms → the 5 s window is generous.

# P12b design notes
- Booking (hotel DB) + deposit (payments DB) must both happen or neither: 2PC with a `decisions` log.
- Crash between the phases leaves both prepared and locked; the decision log says what to do. My RecoverPrepared tool applies it (presumed abort when no decision).
- Cost measured: +3.0 ms median per booking. Weakness: the coordinator blocks both databases while it is down.

# P12c design notes
- Outbox: the note is written with the booking; the relay publishes it; the email service ignores duplicates. Crash before marking → published twice, emailed once.
- Saga replaces 2PC: hold → charge → confirm, with compensations (release, refund). A compensation that cannot succeed (closed card) becomes `stuck` for a human.
- Version vectors: stale edit → 409 VersionStale; edits that did not see each other → 409 EditClash, both kept in `clashes`.
