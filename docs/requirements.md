# Requirements: hotel booking app, version 1

## R1 · Search
A guest or receptionist can list the rooms that are free for given dates.
Check: empty hotel, 12–14 November → R7, R8.
Proof: Free rooms 12-14 Nov: R7, R8

## R2 · Book
A guest or receptionist can book a free room. The app answers with a reservation id.
Check: Maya books R7 for 12–14 November → Accepted R101.
Proof: Maya books R7 12-14 Nov: Accepted R101

## R3 · No clash
A room never has two Confirmed bookings on the same night. Check-out must be after check-in.
Check: Omar asks for R7 on 13–15 → Unavailable. 15–15 → InvalidDates.

More examples:
- Maya R7 12–14 → Confirmed (nights of the 12th and 13th)
- Omar R7 13–15 → Unavailable (shares the night of the 13th)
- Nora R7 14–16 → Accepted (no shared night: Maya checks out on the 14th)

My own examples (R8 is already booked for 20–22 November):
- Ali R8 22–24 → Accepted (R8's guest leaves on the 22nd, no shared night)
- Sara R8 19–21 → Unavailable (shares the night of the 20th)

Proof: Omar books R7 13-15 Nov: Unavailable
Proof: Omar books R8 15-15 Nov: InvalidDates

## R4 · Cancel
A booking can be cancelled. It is kept as Cancelled and no longer blocks the room.
Check: Maya cancels R101 → R7 is free again for 12–14.
Proof: Maya cancels R101: True, then Free rooms 12-14 Nov: R7, R8

## R5 · View
A booking can be looked up by its id.
Check: R101 → Maya, R7, 12–14 November, Confirmed.
Proof: View R101: Maya, R7, 12-14 Nov, Cancelled (after the cancel — the history is kept)
Proof (`--check`): PASS R5 view R101 → "Maya, R7, 12-14 Nov, Confirmed"

## R6 · A failed confirmation never loses a booking (new in P04)
If the email or SMS cannot be sent, the booking stays saved and Accepted; the answer says the notification failed.
Check: the mail server is down, Maya books R7 for 12–14 November → Accepted R101, notificationFailed = true, 1 reservation saved.
Proof: test `a_failed_confirmation_keeps_the_booking` passes (FakeNotificationSender throws on purpose).
