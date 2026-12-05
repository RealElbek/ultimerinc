# Hotel booking app — ASDA practices (Java)

One app, improved practice by practice. Every practice is one commit with a git tag (`P03`, `P04`, …).

| Practice | Topic | What changed | Log |
|---|---|---|---|
| P03 | Hotel UML | First version: UML diagrams, in-memory booking, race demo, `--check` self-test | [P03](docs/practice-log/P03.md) |
| P04 | Refactor | Maven project, SOLID: two interfaces, one class per file, 10 tests, R6 | [P04](docs/practice-log/P04.md) |
| P05 | Contexts | Docs only: quality scenarios S1–S6, four bounded contexts, rule owners, context map | [P05](docs/practice-log/P05.md) |
| P06 | Modules | Four modules with public contracts + internal code, ArchUnit border tests, ADR-001 | [P06](docs/practice-log/P06.md) |

## Run
```bash
mvn -q test
mvn -q compile
java -cp target/classes hotelbooking.Main          # demo
java -cp target/classes hotelbooking.Main --race   # the double-booking race
```
Requires JDK 17+ and Maven.

See one practice: `git show P04 --stat`, or check it out: `git checkout P04`.
