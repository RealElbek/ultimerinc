# Hotel booking app — ASDA practices (Java)

One app, improved practice by practice. Every practice is one commit with a git tag (`P03`, `P04`, …).

| Practice | Topic | What changed | Log |
|---|---|---|---|
| P03 | Hotel UML | First version: UML diagrams, in-memory booking, race demo, `--check` self-test | [P03](docs/practice-log/P03.md) |

## Run
```bash
java HotelBooking.java          # demo
java HotelBooking.java --race   # the double-booking race
java HotelBooking.java --check  # requirement checks
```
Requires JDK 17+ (built with JDK 21).

See the history per practice: `git log --oneline --decorate` and `git show P03 --stat`.
