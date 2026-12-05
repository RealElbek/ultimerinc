# How far behind the replica runs

Measured on my laptop, PostgreSQL 18 in Docker, one replica on the same machine.

| Moment | replay_lag | bytes_behind |
| --- | --- | --- |
| Nothing happening | 2 ms | 0 |
| Straight after inserting 200 000 rows | 3 ms (old) | 32 102 352 |
| One second later | 92 ms | 0 |

Three bursts took 96, 52 and 105 ms until the replica had the last row.

Straight after the burst, replay_lag still showed the last quiet measurement:
it is the lag of the last change the replica confirmed, not of the change it
is still applying. bytes_behind is the honest number at that moment.

So a read sent to the replica within about 100 ms of a large write can miss
it, and a read within a millisecond or two of a single booking can too.