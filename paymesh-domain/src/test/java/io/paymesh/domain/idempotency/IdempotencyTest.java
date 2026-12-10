package io.paymesh.domain.idempotency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class IdempotencyTest {

    @Test
    void fingerprintIsStableAndFieldBoundariesMatter() {
        assertEquals(RequestFingerprint.of("a", "b", "100"), RequestFingerprint.of("a", "b", "100"));
        assertNotEquals(RequestFingerprint.of("a", "b", "100"), RequestFingerprint.of("a", "b", "101"));
        assertNotEquals(RequestFingerprint.of("ab", "c"), RequestFingerprint.of("a", "bc"));
        assertEquals(64, RequestFingerprint.of("x").length());
    }

    @Test
    void concurrentDuplicatesRunTheWorkOnce() throws Exception {
        InFlightRequests<String, Integer> inFlight = new InFlightRequests<>();
        AtomicInteger executions = new AtomicInteger();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);

        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Integer> leader = pool.submit(() -> inFlight.execute("k", () -> {
                started.countDown();
                await(release);
                return executions.incrementAndGet();
            }));
            started.await();

            List<Thread> followers = new ArrayList<>();
            List<Integer> results = java.util.Collections.synchronizedList(new ArrayList<>());
            for (int i = 0; i < 20; i++) {
                followers.add(Thread.ofPlatform().start(
                        () -> results.add(inFlight.execute("k", executions::incrementAndGet))));
            }
            // release the leader only once every follower is parked on its future
            for (Thread follower : followers) {
                while (follower.getState() != Thread.State.WAITING) {
                    Thread.onSpinWait();
                }
            }
            release.countDown();
            for (Thread follower : followers) {
                follower.join();
            }

            assertEquals(1, leader.get());
            assertEquals(1, executions.get());
            assertEquals(20, results.size());
            assertEquals(List.of(1), results.stream().distinct().toList());
            assertEquals(0, inFlight.size());
        }
    }

    @Test
    void failureIsNotCached() {
        InFlightRequests<String, String> inFlight = new InFlightRequests<>();
        assertThrows(IllegalStateException.class, () -> inFlight.execute("k", () -> {
            throw new IllegalStateException("boom");
        }));
        assertEquals("ok", inFlight.execute("k", () -> "ok"));
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
