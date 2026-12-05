# Hotel booking app — ASDA practices (Java)

One app, improved practice by practice. Every practice is one commit with a git tag (`P03`, `P04`, …).

| Practice | Topic | What changed | Log |
|---|---|---|---|
| P03 | Hotel UML | First version: UML diagrams, in-memory booking, race demo, `--check` self-test | [P03](docs/practice-log/P03.md) |
| P04 | Refactor | Maven project, SOLID: two interfaces, one class per file, 10 tests, R6 | [P04](docs/practice-log/P04.md) |
| P05 | Contexts | Docs only: quality scenarios S1–S6, four bounded contexts, rule owners, context map | [P05](docs/practice-log/P05.md) |
| P06 | Modules | Four modules with public contracts + internal code, ArchUnit border tests, ADR-001 | [P06](docs/practice-log/P06.md) |
| P07 | API + PostgreSQL | HTTP API (3 endpoints, problem details, pagination), PostgreSQL store, Docker, 27 tests | [P07](docs/practice-log/P07.md) |
| P08 | Cache the search | Redis cache-aside (TTL + version invalidation), /stats, measurement tool, HOTEL_CACHE=off switch, 30 tests | [P08](docs/practice-log/P08.md) |
| P09 | Protect the last seat | Exclusion constraint + sequence fix the race; works across 2 app instances; S2 met (100 pairs, 0 double bookings), 33 tests | [P09](docs/practice-log/P09.md) |
| P10 | Bounded async work | Emails on a bounded queue + workers; bookings never wait; counts in /stats; 38 tests | [P10](docs/practice-log/P10.md) |
| P11 | Safe retry | Idempotency-Key claimed in the booking transaction, 422 on reuse, retry with backoff+jitter+deadline; RetryStorm (20 at once -> 1 booking); 42 tests | [P11](docs/practice-log/P11.md) |
| P12 | Read replica | Streaming replica for reads, read-your-writes cookie, Hotel-Read-From header, GET /reservations/{id}; measured lag (median 4.1 ms); 46 tests | [P12](docs/practice-log/P12.md) |
| P12b | Two-phase commit | Deposit in a second database, PREPARE/decision/COMMIT PREPARED, crash between phases; RecoverPrepared tool; 2PC costs +3.0 ms; 50 tests | [P12b](docs/practice-log/P12b.md) |
| P12c | Outbox, saga, clashes | Outbox + relay + broker (email exactly once), booking saga with compensation and recovery, version vectors for concurrent edits; 64 tests | [P12c](docs/practice-log/P12c.md) |

## Run (from P07: Spring Boot + Docker)
```bash
docker compose up -d --wait          # PostgreSQL (set HOTEL_DB_PORT=15432 if 5432 is taken)
mvn -q test
mvn -q package && java -jar target/hotel-booking-1.0.jar --demo
mvn -q spring-boot:run                # API on http://localhost:5080
```

## Run (P03-P06)
```bash
mvn -q test
mvn -q compile
java -cp target/classes hotelbooking.Main          # demo
java -cp target/classes hotelbooking.Main --race   # the double-booking race
```
Requires JDK 17+ and Maven.

See one practice: `git show P04 --stat`, or check it out: `git checkout P04`.
