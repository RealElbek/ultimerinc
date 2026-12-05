# Quality scenarios

## Stakeholders

| Who | What they care about |
|---|---|
| Guest | Finds a free room quickly; never loses a booking |
| Receptionist | Never promises one room twice; can cancel at the desk |
| Hotel manager (domain expert) | Knows the rules; wants deposits and SMS soon |
| Development team | Can change one area without breaking the others |
| Email/SMS and payment providers | Outside systems that can be slow or down |

## S3 · Availability: a failed message keeps the booking

| Part | S3 |
|---|---|
| Source | The email provider |
| Stimulus | It stops answering |
| Environment | For 10 minutes, during normal bookings |
| Artifact | BookingService.reserve and the notification sender |
| Response | Every valid booking is still Accepted and saved; the failed message is reported |
| Measure | 0 lost bookings; every failed message is counted |
| Checked in | P04 (R6 test, done) and P10 |

## S1 · Performance: many guests search at once

| Part | S1 |
|---|---|
| Source | 200 guests |
| Stimulus | They search free rooms for 12–14 Nov |
| Environment | Within one minute, normal load |
| Artifact | The free-room search in BookingService (findFreeRooms) |
| Response | Every guest gets the correct free rooms |
| Measure | p95 response time ≤ 1 second |
| Checked in | P08 (cache), P23 (load test) |

## S2 · Data integrity: two guests, one room, same moment

| Part | S2 |
|---|---|
| Source | 100 pairs of guests |
| Stimulus | Each pair books the same room and nights |
| Environment | At the same moment (concurrent requests) |
| Artifact | BookingService.reserve and the reservation store |
| Response | Exactly one Confirmed reservation per pair; the other is refused as Unavailable |
| Measure | 0 double bookings out of 100 pairs |
| Checked in | P09 |

## S4 · Security: reading someone else's booking

| Part | S4 |
|---|---|
| Source | A guest (attacker) |
| Stimulus | Tries 100 times to read another guest's reservation |
| Environment | Logged in as herself, normal operation |
| Artifact | View a booking (R5) |
| Response | The app refuses every attempt |
| Measure | 0 reservations shown to the wrong guest |
| Checked in | P21 |

## S5 · Modifiability: adding SMS

| Part | S5 |
|---|---|
| Source | The hotel manager |
| Stimulus | Asks for SMS confirmations as well as email |
| Environment | At development time |
| Artifact | The notification code |
| Response | SMS is added as a new class; BookingService is not edited |
| Measure | BookingService: 0 lines changed; at most 2 files change |
| Checked in | P04 (SmsNotificationSender, done) |

## S6 · Sustainability: less energy per search

| Part | S6 |
|---|---|
| Source | The development team |
| Stimulus | Runs the same 1,000 searches before and after a change |
| Environment | Same machine, same data |
| Artifact | The free-room search |
| Response | The changed version does less work for the same answers |
| Measure | At least 20% fewer watt-hours per 1,000 completed searches |
| Checked in | P08, P24 |

## My addition: status today

| Scenario | Met today? | Evidence |
|---|---|---|
| S1 | Not measured yet | – |
| S2 | ✅ Yes (since P09) | 100 pairs at once: 100 correct, 0 double bookings (`tools/RaceMany.java`, proof/P09-output.txt) |
| S3 | ✅ Yes (in-process) | test `a_failed_confirmation_keeps_the_booking` |
| S4 | Not measured yet | no logins in the app yet |
| S5 | ✅ Yes | `SmsNotificationSender` added in P04, BookingService untouched |
| S6 | Not measured yet | – |
