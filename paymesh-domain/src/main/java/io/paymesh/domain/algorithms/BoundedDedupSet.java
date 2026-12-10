package io.paymesh.domain.algorithms;

import java.util.ArrayDeque;
import java.util.HashSet;

/**
 * Remembers the last {@code capacity} ids. A fast path only: an id that has been evicted, or seen
 * by another instance, must still be caught by the processed_events table.
 */
public final class BoundedDedupSet<T> {

    private final int capacity;
    private final HashSet<T> seen = new HashSet<>();
    private final ArrayDeque<T> order = new ArrayDeque<>();

    public BoundedDedupSet(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.capacity = capacity;
    }

    /** @return true if the id was not already remembered */
    public synchronized boolean add(T id) {
        if (!seen.add(id)) {
            return false;
        }
        order.addLast(id);
        if (order.size() > capacity) {
            seen.remove(order.pollFirst());
        }
        return true;
    }

    public synchronized boolean contains(T id) {
        return seen.contains(id);
    }
}
