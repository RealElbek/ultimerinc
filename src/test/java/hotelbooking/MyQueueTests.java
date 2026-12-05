package hotelbooking;

// My improvement in P10: two properties of the bounded queue that the course tests do not check.
//  1. Thread safety: 10 request threads hand over 500 confirmations at the same moment. Every one is
//     either accepted or rejected (nothing vanishes), and the queue never holds more than its bound.
//  2. A failed email is visible: the counts no longer balance (accepted > completed + queued).
//     This is the signal docs/queue-trace.md describes - here it is proven by a test.
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import hotelbooking.notifications.Confirmation;
import hotelbooking.notifications.NotificationCounts;
import hotelbooking.notifications.internal.EmailNotificationSender;
import hotelbooking.notifications.internal.QueuedNotificationSender;
import org.junit.jupiter.api.Test;

class MyQueueTests {
    static Confirmation confirmation(int n) {
        return new Confirmation("R" + n, "guest" + n + "@example.com", "R7", LocalDate.of(2026, 11, 12), LocalDate.of(2026, 11, 14));
    }

    @Test
    void manyThreadsAtOnceNeverExceedTheBoundAndNothingVanishes() throws Exception {
        int capacity = 10;
        // A slow sender (50 ms per email) so the queue fills up during the burst.
        QueuedNotificationSender queue = new QueuedNotificationSender(new EmailNotificationSender(0.05), capacity, 1);
        ExecutorService requests = Executors.newFixedThreadPool(10);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger highestQueued = new AtomicInteger();
        for (int t = 0; t < 10; t++) {
            int thread = t;
            requests.submit(() -> {
                go.await();
                for (int i = 0; i < 50; i++) {
                    queue.sendConfirmation(confirmation(thread * 100 + i));
                    highestQueued.accumulateAndGet(queue.counts().queued(), Math::max);
                }
                return null;
            });
        }
        go.countDown();
        requests.shutdown();
        assertTrue(requests.awaitTermination(10, TimeUnit.SECONDS));
        NotificationCounts counts = queue.counts();
        queue.close(false);
        assertEquals(500, counts.accepted() + counts.rejected(), "every confirmation is either accepted or rejected");
        assertTrue(highestQueued.get() <= capacity, "the queue never holds more than its bound, saw " + highestQueued.get());
    }

    @Test
    void aFailedEmailShowsUpAsAGapInTheCounts() {
        // A sender whose mail server is down: every send throws.
        QueuedNotificationSender queue = new QueuedNotificationSender(confirmation -> {
            throw new IllegalStateException("The mail server is down.");
        }, 10, 1);
        for (int i = 0; i < 3; i++) queue.sendConfirmation(confirmation(i));
        queue.close(true); // drain: the worker takes all three and fails on each
        NotificationCounts counts = queue.counts();
        assertEquals(3, counts.accepted());
        assertEquals(0, counts.completed());
        assertEquals(0, counts.queued());
        // accepted != completed + queued -> 3 emails were lost, and the numbers show it.
        assertEquals(3, counts.accepted() - counts.completed() - counts.queued());
    }
}
