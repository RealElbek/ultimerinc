package hotelbooking.api;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntConsumer;
import java.util.function.IntUnaryOperator;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

// P11 Step 6: retrying without making the problem worse.
//
// Two rules, and a third that matters more than both.
//   backoff   wait longer after each failure - 100 ms, 200, 400 ... up to a 3200 ms ceiling
//   jitter    wait a RANDOM time between 0 and that ceiling, so clients that failed together do
//             not come back together and re-create the overload that caused the failure
//   deadline  stop when the next wait would pass the moment the caller stops waiting
//
// The deadline is the rule people leave out, and it is the one that stops a retry loop running
// long after nobody is listening for the answer. It is measured on a clock, so it counts the
// attempts as well as the waits: an attempt that takes 5 s to fail uses 5 s of a 10 s deadline.
public final class Retry {
    public static final int BASE_MS = 100;
    public static final int CEILING_MS = 3200;

    private Retry() {
    }

    // Full jitter: anywhere from 0 to the ceiling, a real sleep and the real clock.
    public static <T> T withBackoff(Supplier<T> operation, int deadlineMs) {
        return withBackoff(operation, deadlineMs, ceiling -> ThreadLocalRandom.current().nextInt(ceiling + 1), Retry::sleep);
    }

    // The real clock, with the wait and the sleep a caller chose.
    public static <T> T withBackoff(Supplier<T> operation, int deadlineMs, IntUnaryOperator wait, IntConsumer sleep) {
        return withBackoff(operation, deadlineMs, wait, sleep, Retry::monotonicMillis);
    }

    // Runs operation until it returns without throwing, or until the deadline. The last failure is
    // rethrown: a caller that has run out of budget is told why, not given a silent null.
    // wait picks the pause for a ceiling, sleep takes it and now reads the clock in milliseconds;
    // a test passes its own to count them.
    public static <T> T withBackoff(Supplier<T> operation, int deadlineMs, IntUnaryOperator wait, IntConsumer sleep,
            LongSupplier now) {
        long start = now.getAsLong();
        int ceiling = BASE_MS;
        while (true) {
            try {
                return operation.get();
            } catch (RuntimeException failure) {
                int pause = wait.applyAsInt(ceiling);
                // Ask BEFORE waiting: a wait that ends past the deadline is time spent on an
                // answer nobody will read. The clock has also run during the attempt itself.
                if (now.getAsLong() - start + pause > deadlineMs) throw failure;
                sleep.accept(pause);
                // Doubled up to the ceiling rather than computed as a power of two, which would
                // overflow an int after enough attempts with short random waits.
                ceiling = Math.min(ceiling * 2, CEILING_MS);
            }
        }
    }

    // A monotonic clock: it never jumps back, unlike the wall clock.
    private static long monotonicMillis() {
        return System.nanoTime() / 1_000_000;
    }

    private static void sleep(int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException interrupted) {
            // Keep the request to stop for whoever owns this thread. The loop still ends, because
            // the deadline is read from the clock, but every later sleep returns at once, so the
            // attempts that remain come back to back.
            Thread.currentThread().interrupt();
        }
    }
}
