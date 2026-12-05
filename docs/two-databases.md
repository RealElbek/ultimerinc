# Two databases, one booking

## One after the other (Step 2)

Omar books R8 for the night of 24 December: booking R901 and a deposit of 120 EUR.

| Moment | Hotel database | Payments database |
|--------|----------------|-------------------|
| Both pieces of work done | R901 written, not committed | 120 taken from Omar, payment written, not committed |
| The hotel database commits | R901 committed: everybody can see it | still not committed |
| The app dies before the second COMMIT | R901 Confirmed | the transaction is rolled back: no payment, Omar still has 500.00 |

A booking with no payment. Nothing anywhere records that the two belonged together, so nothing will
ever finish the second half. The only repair is by hand - `DELETE FROM reservations WHERE id = 'R901'` -
and only if somebody notices.

## Promises first (Step 2)

The same booking, R902, with `PREPARE TRANSACTION` instead of `COMMIT`.

| Moment | Hotel database | Payments database |
|--------|----------------|-------------------|
| Both prepared | booking-R902: nobody can see it | payment-R902: Omar still shows 500.00 |
| Both psql sessions closed | still prepared | still prepared |
| Decision written | decisions: R902 commit | - |
| COMMIT PREPARED on both | R902 Confirmed | 120.00 taken, Omar has 380.00 |

The promises outlived the sessions that made them. Whoever comes back - you, or a restarted
coordinator - can finish the job, because each side is still holding its half.

## The coordinator dies between the phases (Step 5)

Maya books R7 for 12-14 November (R105, 240 EUR) with HOTEL_CRASH_BETWEEN_PHASES=1. The app writes the
decision and stops before telling either database.

- Left behind: booking-R105 on the hotel database, payment-R105 on payments, and decisions: R105 commit.
  Maya's balance still shows 260.00.
- Omar books R7 for 13-15 November and waits. `pg_stat_activity` shows his INSERT as
  `Lock | transactionid`, blocked by `{0}`: not by a process - by a promise.
- The locks no session holds (pid empty): on the hotel database `reservations`, its primary key, the
  `reservations_no_overlap` constraint, the `reservation_ids` sequence and the transaction itself;
  on payments `accounts`, its primary key, `payments` and the transaction.
- The decisions table says commit, so both were finished with `COMMIT PREPARED`. Omar's terminal
  answered 409 half a second later. Maya has R7 and 20.00 left; Omar's 240 was never taken.

If the table had had no row for R105, nobody could have been told to commit, and `ROLLBACK PREPARED`
on both would have been the right finish - Omar would then have got the room.
