# What two-phase commit costs

Measured with the Step 4 tool: the same job - one row in each database - 200 times each way,
after 20 to warm up, both databases in Docker Desktop on one laptop.

| Run | One after the other (median) | Two-phase commit (median) | Two-phase adds |
|-----|------------------------------|---------------------------|----------------|
| 1   | 5.2 ms                       | 12.8 ms                   | 7.6 ms         |
| 2   | 5.1 ms                       | 12.5 ms                   | 7.4 ms         |
| 3   | 5.2 ms                       | 12.8 ms                   | 7.5 ms         |

Why about two and a half times: one after the other writes to disk twice (two commits). Two-phase
commit writes five times - two PREPAREs, the decision row, two COMMIT PREPAREDs - and each waits for
its own disk.

What the number does not show: for the whole 12.8 ms the room and the guest's money are locked, not
for a moment at the end. With the two databases in different cities, every one of those writes
would also wait for the network.
