# The confirmation email, taken out of the request

## What the email was costing the guest

With `HOTEL_EMAIL_SECONDS=1`, a booking that takes about 4 ms of real work took
a full second, because the request waited for the confirmation email before answering.

```
BookingService.reserve(Maya, R7, 1-2 December)
  Accepted in 1.02 s

Of that second, the booking itself took under a millisecond. The rest was the confirmation email,
sent inside the request while the guest waited for a room that was already theirs.
```

Thirty of them, one after another:

```
Thirty bookings, one after another, with the email sent inside the request:

Accepted: 30
Rejected: 0
Slowest booking: 1.02 s
Total: 30.3 s

Thirty seconds to do about thirty milliseconds of work. Every guest waited a full second for a
room that was already theirs.
```

## With a queue in front of the sender

The booking writes the job onto a queue and answers. A background worker sends the email.

```
BookingService.reserve(Maya, R7, 1-2 December)
  Accepted in under 1 ms
  completed=0  queued=1

The same booking, with the same one-second email sender. The email has not been sent: it is on the
queue, and the worker will send it. Over HTTP the whole request comes back in about 30 ms, almost
all of which is HTTP and the database rather than anything to do with the email.
```

## Why an unbounded queue is not the answer

```
Sending 30 bookings, one after another...

Accepted: 30
Rejected: 0
Slowest booking: 31 ms
Total: 0.1 s

GET /stats
{"notificationsAccepted":30,"notificationsRejected":0,"notificationsCompleted":0,"notificationsQueued":29}

Every guest was answered at once - and 29 emails are sitting in memory, waiting for a worker
that sends one a second. Nothing refused them, and nothing would have refused 30,000.
```

Nothing refused those 29 jobs, and nothing would have refused 30,000. An unbounded queue does not
remove the problem of a slow consumer; it hides it, until the process runs out of memory and takes
the bookings down with it. The queue has no limit, so the limit becomes the machine.

## With a bound, and counted rejections

The queue holds 10. When it is full, a new job is refused and counted rather than waited for.

```
Sending 30 bookings, one after another...

Accepted: 30
Rejected: 0
Slowest booking: 47 ms
Total: 0.1 s

GET /stats
{"notificationsAccepted":11,"notificationsRejected":19,"notificationsCompleted":0,"notificationsQueued":10}

Read the two lines together. Every booking was accepted - all 30 guests have their rooms - and
19 confirmation emails were refused on purpose, because the queue was full. The booking and the
email now succeed and fail separately, which is the whole point.
```

And once the worker has caught up:

```
GET /stats, eleven seconds later
{"notificationsAccepted":11,"notificationsRejected":19,"notificationsCompleted":11,"notificationsQueued":0}

accepted 11 = completed 11 + queued 0. Everything the queue took, it finished.
```

The exact split depends on how fast the burst arrives compared with the worker.
Over HTTP the burst takes about 0.1 s, long enough for the worker to take one job and free a slot,
so it is 11 and 19. Driven in-process, the burst is over in under a millisecond and the worker has
not moved, so it is 10 and 20. Do not memorise either number. Three things are always true:

  1. queued never goes above the bound. That is what "bounded" means.
  2. every booking succeeds. A refused email is not a refused room.
  3. accepted = completed + queued + whatever is in flight. A worker part-way through sending a
     job has taken it off the queue and not finished it, so at most one job per worker sits in
     neither number. Once nothing is in flight the two sides balance exactly, and if they still
     do not, work was lost.

## The numbers, and what each one means

| Counter | What it counts | What it tells you |
|---|---|---|
| accepted | Jobs the queue took | How much work the app promised to do |
| rejected | Jobs refused because the queue was full | How much work it refused to promise - visible, countable, and deliberate |
| completed | Jobs the worker finished | How much it actually did |
| queued | Jobs waiting right now | How far behind the worker is |

The invariant worth checking is `accepted = completed + queued`, **once nothing is in flight**.
That caveat is not pedantry: a worker part-way through sending a job has taken it off the queue and
has not finished it, so it is in neither number, and the two sides are allowed to differ by up to
one job per worker. Stop the workers, then check: if the two sides still do not balance, work has
been lost somewhere and these counters are the only way you would know.

## What a rejected email is, and is not

A rejected email is **not** a failed booking. All 30 guests got their rooms; 19 of them did not get
a confirmation. That separation is deliberate and it is the R6 rule from P04 again: the booking is
already saved, so a failed message must not undo it or hide it.

It is also not free. Nineteen guests have a reservation nobody told them about, and the only reason
that is tolerable is that the number is counted and visible. A queue that silently dropped them
would look exactly like a queue that was coping.

## What stopping the app does

Asked to stop politely, the worker finishes what it has been given:

```
Stopping the app with 10 confirmations accepted and 3 sent so far...

Draining the notification queue: 7 to go
Notification worker stopped.

accepted=10  completed=10  queued=0
Nobody was owed an email.
```

Without the drain, it stops where it is:

```
Stopping the app with 10 confirmations accepted and 3 sent so far...

(no drain) Notification worker stopped.

accepted=10  completed=4  queued=6
accepted == completed + queued: True
```

Look carefully at the second one: accepted == completed + queued is still true.

Nothing has been lost yet. Those six confirmations are still on the queue, counted honestly as
queued. They are lost a second later, when the process exits and the queue goes with it - and at
that moment no counter changes, no log line is written, and nothing anywhere remembers that six
guests were owed an email.

That is why the drain exists, and it is also why the drain is not enough. It makes a polite
shutdown lose nothing. It does nothing at all for kill -9.

## What this design still loses

The queue is in memory. If the process is killed rather than asked to stop - `kill -9`, a crashed
container, a power cut - everything on it is gone, and nothing anywhere records that those guests
were owed an email. Draining on shutdown handles the polite case and only the polite case.

The honest fix is a durable queue: write the job into the database in the same transaction as the
booking, so the job and the reservation are saved or lost together. That is the transactional
outbox, and **P17 builds it**. Until then, the bound and the counters are what make the loss
visible rather than invisible, and that is the whole of what they buy.
