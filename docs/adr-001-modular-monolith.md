# ADR-001: Start the hotel booking app as a modular monolith

Status: Accepted, P06

## Context
One small team builds and releases the whole app. The hotel has four business
areas (docs/contexts.md): Rooms, Reservations, Payments and Notifications. The most
important scenarios are S2 (no double booking) and S3 (a failed message keeps the booking).
Nothing needs to be released or scaled on its own yet.

## Decision
One app with four modules (Java packages). Each module has a public contract
(the classes directly in its package) and internal code (its `internal` package).
Reservations owns the booking rule. Only `Main` wires internal classes together.
Architecture tests stop modules from using each other's internal code.

## Alternatives considered
- **Separate services** for Payments and Notifications: independent releases and
  scaling, but network failures, retries, more deployments and more monitoring.
- **Keep one flat package** (P04): simplest, but nothing stops one area from reaching
  into another, and the P05 borders would exist only on paper.

## Consequences
+ One build, one deployment, local method calls; S2 is checked in one place.
+ The borders are checked automatically (ArchUnit, plus my import check that needs no library).
- All modules are released together.
- The borders hold only while the architecture tests run.

## Revisit when
A module needs its own release schedule or its own scaling, measured, not guessed
(P13 makes that decision with real reasons).
