package io.paymesh.domain.algorithms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class AlgorithmsTest {

    @Test
    void lruEvictsTheLeastRecentlyUsed() {
        LruCache<String, Integer> cache = new LruCache<>(2);
        cache.put("a", 1);
        cache.put("b", 2);
        cache.get("a");
        cache.put("c", 3);
        assertEquals(Optional.of(1), cache.get("a"));
        assertEquals(Optional.empty(), cache.get("b"));
        assertEquals(2, cache.size());
        cache.invalidate("a");
        assertEquals(Optional.empty(), cache.get("a"));
    }

    @Test
    void rateLimiterSlidesRatherThanResetting() {
        AtomicLong now = new AtomicLong();
        var limiter = new SlidingWindowRateLimiter(2, Duration.ofNanos(100), now::get);
        assertTrue(limiter.tryAcquire("u"));       // t=0
        now.set(90);
        assertTrue(limiter.tryAcquire("u"));       // t=90
        assertFalse(limiter.tryAcquire("u"));
        now.set(100);
        assertTrue(limiter.tryAcquire("u"));       // t=0 has left the window
        assertFalse(limiter.tryAcquire("u"));      // t=90 and t=100 remain
        assertTrue(limiter.tryAcquire("other"));
        now.set(500);
        limiter.evictIdle();
        assertEquals(0, limiter.trackedKeys());
    }

    @Test
    void rateLimiterHoldsUnderContention() {
        var limiter = new SlidingWindowRateLimiter(100, Duration.ofHours(1), System::nanoTime);
        AtomicInteger accepted = new AtomicInteger();
        try (var pool = Executors.newFixedThreadPool(16)) {
            for (int i = 0; i < 2_000; i++) {
                pool.submit(() -> {
                    if (limiter.tryAcquire("u")) {
                        accepted.incrementAndGet();
                    }
                });
            }
        }
        assertEquals(100, accepted.get());
    }

    @Test
    void retrySchedulerReturnsDueWorkEarliestFirst() {
        RetryScheduler<String> scheduler = new RetryScheduler<>();
        Instant t = Instant.parse("2026-01-01T00:00:00Z");
        scheduler.schedule("late", t.plusSeconds(30));
        scheduler.schedule("first", t.plusSeconds(10));
        scheduler.schedule("second", t.plusSeconds(10));
        assertEquals(Optional.of(t.plusSeconds(10)), scheduler.nextDueAt());
        assertEquals(List.of(), scheduler.pollDue(t));
        assertEquals(List.of("first", "second"), scheduler.pollDue(t.plusSeconds(10)));
        assertEquals(1, scheduler.size());
    }

    @Test
    void backoffGrowsAndIsCapped() {
        Backoff backoff = new Backoff(Duration.ofMillis(100), Duration.ofSeconds(2));
        Random random = new Random(3);
        for (int i = 0; i < 200; i++) {
            long first = backoff.delay(1, random).toMillis();
            long third = backoff.delay(3, random).toMillis();
            long huge = backoff.delay(1_000, random).toMillis();
            assertTrue(first >= 50 && first <= 100);
            assertTrue(third >= 200 && third <= 400);
            assertTrue(huge >= 1000 && huge <= 2000);
        }
    }

    @Test
    void dedupSetIsBounded() {
        BoundedDedupSet<String> set = new BoundedDedupSet<>(2);
        assertTrue(set.add("a"));
        assertFalse(set.add("a"));
        set.add("b");
        set.add("c");
        assertFalse(set.contains("a"));
        assertTrue(set.contains("c"));
    }

    @Test
    void eventQueueIsFifoAndRefusesWhenFull() {
        BoundedEventQueue<Integer> queue = new BoundedEventQueue<>(3);
        assertTrue(queue.offer(1));
        assertTrue(queue.offer(2));
        assertTrue(queue.offer(3));
        assertFalse(queue.offer(4));
        assertEquals(List.of(1, 2), queue.drain(2));
        assertEquals(1, queue.size());
    }
}
