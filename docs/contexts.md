# Hotel contexts

## Words

| Word | Meaning here | Name in our code |
|---|---|---|
| Stay | Check-in to check-out, half-open: 12–14 Nov = the nights of the 12th and 13th | DateRange |
| Reservation | Guest + room + stay + status, with an id such as R101 | Reservation |
| Confirmed | The room is promised to this guest for these nights | ReservationStatus.CONFIRMED |
| Guest | The person the room is for, with a name and an email (Maya, maya@example.com) | Guest |
| Room | A room the hotel sells, such as R7 | Room (number, type) |
| Room type | The kind of room: Standard or Deluxe | Room.type |
| Nightly price | What one night in the room costs; Deluxe costs more | not in code yet |
| Out of service | A room that cannot be sold for a while, e.g. R8 under repair | not in code yet |
| Cancelled | The promise is withdrawn; the nights are free again | ReservationStatus.CANCELLED |
| Book | Ask for a room for a stay; the answer is Accepted, Unavailable or InvalidDates | BookingService.reserve(guest, room, stay) |
| Cancel | Withdraw a reservation by its id (Maya cancels R101) | BookingService.cancel(reservationId) |
| Free rooms | Rooms no Confirmed reservation blocks for a stay | BookingService.findFreeRooms(stay) |
| Deposit | 30% of the stay's price, taken when the guest books | not in code yet |
| Paid | The deposit was taken successfully | not in code yet |
| Declined | The card refused the deposit | not in code yet |
| Confirmation message | The email or SMS telling the guest the booking is Confirmed | NotificationSender.sendConfirmation(reservation) |
| Sent | The message reached the provider | not in code yet |
| Failed | The message could not be sent; the booking is not affected (R6) | not in code yet (BookingResult.notificationFailed) |

## Rooms

Job: knows which rooms the hotel sells.

| Word | Meaning here |
|---|---|
| Room | Number, type, nightly price, in or out of service: R8 Deluxe |
| Room type | Standard or Deluxe |
| Nightly price | What one night costs, set by the room type |
| Out of service | The room is not offered to guests for a while |

Rules this context owns:
- A room that is out of service is not offered to guests. (card 4)
- The nightly price depends on the room type. (card 5)

Needs from other contexts: nothing.
Tells other contexts: the list of rooms, when Reservations asks.

## Reservations

Job: decides whether a guest gets a room for some nights, and keeps every reservation.

| Word | Meaning here |
|---|---|
| Stay | Check-in to check-out, half-open: 12–14 Nov = the nights of the 12th and 13th |
| Reservation | Guest + room number + stay + status, with an id such as R101 |
| Confirmed | The room is promised to this guest for these nights |
| Cancelled | The promise is withdrawn; the nights are free again |
| Guest | Who the reservation is for |
| Book | Ask for a room for a stay |
| Cancel | Withdraw a reservation |
| Free rooms | Rooms without a Confirmed reservation sharing a night |

Rules this context owns:
- A room never has two Confirmed reservations that share a night. (card 1)
- Check-out must be after check-in. (card 2)
- Cancelling a reservation frees its nights for new bookings. (card 3)

Needs from other contexts: the list of rooms (Rooms); a deposit taken (Payments, from P17).
Tells other contexts: ReservationConfirmed (Notifications).

## Payments

Job: takes deposits and records whether they were paid.

| Word | Meaning here |
|---|---|
| Deposit | 30% of the stay's price, for one reservation id |
| Paid | The deposit was taken |
| Declined | The card refused the deposit |

Rules this context owns:
- The deposit is 30% of the stay's price. (card 6)
- Only a Paid deposit can be refunded. (card 7)

Needs from other contexts: the nightly price (Rooms).
Tells other contexts: Paid or Declined, as the answer to "take a deposit".

## Notifications

Job: tells guests what happened, by email or SMS.

| Word | Meaning here |
|---|---|
| Confirmation message | The email/SMS saying a booking is Confirmed |
| Sent | The provider accepted the message |
| Failed | The message could not be sent |

Rules this context owns:
- A failed message is recorded as Failed and never changes the reservation. (card 8)

Needs from other contexts: nothing (the event carries every field it needs).
Tells other contexts: nothing.

## Same word, different meaning

| Word | Rooms | Reservations | Payments | Notifications |
|---|---|---|---|---|
| Status | In service / out of service | Confirmed / Cancelled | Paid / Declined | Sent / Failed |
| Room | R8 with its type, nightly price and service state | Only the number R8 on a reservation | Not used | Text in the message: "Room R8" |
| Cancel | Take a room off sale | Withdraw a reservation, freeing its nights | Refund a deposit | Not used |

If Notifications could set a reservation's status to Failed, a failed SMS would overwrite Maya's Confirmed R101, and Maya would lose R7 because of a message — exactly what rule R6 forbids.

## Rule owners

| Card | Rule | Owner | Why this owner |
|---|---|---|---|
| 1 | A room never has two Confirmed reservations that share a night. | Reservations | It keeps every reservation of the room, so it can check them all together. |
| 2 | Check-out must be after check-in. | Reservations | It owns the stay (DateRange) that the rule reads. |
| 3 | Cancelling a reservation frees its nights for new bookings. | Reservations | It owns the reservation's status and the overlap check that reads it. |
| 4 | A room that is out of service is not offered to guests. | Rooms | Only Rooms keeps the in/out-of-service state. |
| 5 | The nightly price depends on the room type. | Rooms | Rooms keeps both the type and the price. |
| 6 | The deposit is 30% of the stay's price. | Payments | Money rules belong to Payments; it asks Rooms for the nightly price. |
| 7 | Only a Paid deposit can be refunded. | Payments | Only Payments keeps the deposit's Paid/Declined status. |
| 8 | A failed message is recorded as Failed and never changes the reservation. | Notifications | It keeps each message's Sent/Failed status, separate from the reservation. |

## Between contexts

### Reservations → Rooms: which rooms exist? (question)

Sent when: a guest searches free rooms or books.
What Reservations sends: nothing (later: a stay, so out-of-service rooms can be left out).
The answer and its fields: each room's number and type — R7 Standard, R8 Deluxe.
Never crosses: prices or service history; Reservations only needs number and type.

### Reservations → Payments: take a deposit (question, from P17)

Sent when: a booking passes the overlap check, before it is Confirmed.
What Reservations sends: reservationId (R101) and amount.
The answer and its fields: Paid or Declined.
Never crosses: card numbers; Reservations never sees them.

### Reservations → Notifications: ReservationConfirmed (event)

Sent when: a reservation is saved as Confirmed.

Fields:
- reservationId: R101
- guestEmail: maya@example.com
- roomNumber: R7
- checkIn: 2026-11-12
- checkOut: 2026-11-14

Reservations does not wait for an answer. A failed message never changes R101 (rule R6).

Never crosses: Reservations' list of reservations. Notifications never reads it.

## My addition: where each rule lives in the code today

| Card | Code today | Test |
|---|---|---|
| 1 | `Reservation.blocks()` + `DateRange.overlaps()` | `omar_is_refused_when_a_night_is_shared` |
| 2 | `DateRange.isValid()` | `check_out_must_be_after_check_in` |
| 3 | `Reservation.cancel()` | `cancelling_frees_the_room_again` |
| 4–7 | not in code yet | – |
| 8 | `BookingService.reserve()` catches the sender's failure | `a_failed_confirmation_keeps_the_booking` |

Gap found: today `NotificationSender` takes the whole `Reservation` — Notifications can see Reservations' class. P06 fixes this with its own `Confirmation` type.
