# The confirmation that was owed

## Step 1: P12b's app, killed after the commit

- Maya booked R7, 12-14 November: 201, R101. /stats: accepted 1, completed 0 - the email was in the queue.
- The app was killed by its process id. After the restart: R101 Confirmed, Maya 260.00, /stats all 0,
  and eleven seconds later still no email.
- Nothing anywhere recorded that an email was owed: the queue lived only in the app's memory.

## Step 2: the outbox

- With the broker stopped, Maya's booking still answered 201. Note 9001 waited in the outbox (sent = f)
  and the relay said once that the broker did not answer. When the broker came back, the note was
  published, marked sent, and one email was sent.
- With HOTEL_CRASH_BEFORE_MARK=1 the app stopped after publishing note 9002 and before marking it. After
  the restart the relay published 9002 again: the stream has it twice (XLEN 3). The email service sent
  one email and skipped the second copy: "Note 9002 again: already handled".
- Publish first, then mark: a crash can repeat a note, never lose it. The email service's table of
  handled notes is what makes the repeat harmless.
