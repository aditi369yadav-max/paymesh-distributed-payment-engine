package io.paymesh.domain.algorithms;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Sliding window log: at most {@code limit} accepted calls per key in any window-long span.
 * In-process fallback for when Redis is unavailable.
 */
public final class SlidingWindowRateLimiter {

    private final int limit;
    private final long windowNanos;
    private final LongSupplier nanoClock;
    private final ConcurrentHashMap<String, ArrayDeque<Long>> hits = new ConcurrentHashMap<>();

    public SlidingWindowRateLimiter(int limit, Duration window, LongSupplier nanoClock) {
        if (limit < 1 || window.isZero() || window.isNegative()) {
            throw new IllegalArgumentException("limit and window must be positive");
        }
        this.limit = limit;
        this.windowNanos = window.toNanos();
        this.nanoClock = nanoClock;
    }

    public boolean tryAcquire(String key) {
        boolean[] allowed = new boolean[1];
        // compute() makes the read-trim-append atomic per key
        hits.compute(key, (k, log) -> {
            ArrayDeque<Long> deque = log == null ? new ArrayDeque<>() : log;
            long now = nanoClock.getAsLong();
            trim(deque, now);
            if (deque.size() < limit) {
                deque.addLast(now);
                allowed[0] = true;
            }
            return deque;
        });
        return allowed[0];
    }

    /** Drops keys with no recent calls; schedule this to bound memory. */
    public void evictIdle() {
        for (String key : hits.keySet()) {
            hits.computeIfPresent(key, (k, deque) -> {
                trim(deque, nanoClock.getAsLong());
                return deque.isEmpty() ? null : deque;
            });
        }
    }

    public int trackedKeys() {
        return hits.size();
    }

    private void trim(ArrayDeque<Long> deque, long now) {
        while (!deque.isEmpty() && now - deque.peekFirst() >= windowNanos) {
            deque.pollFirst();
        }
    }
}
