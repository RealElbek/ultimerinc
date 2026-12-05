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
