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
