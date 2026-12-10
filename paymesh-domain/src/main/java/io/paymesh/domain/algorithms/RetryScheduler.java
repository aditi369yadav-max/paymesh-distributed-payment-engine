package io.paymesh.domain.algorithms;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.PriorityQueue;

/** Min-heap of due times. A wake-up hint only; the database decides who gets the work. */
public final class RetryScheduler<T> {

    private record Scheduled<T>(Instant dueAt, long sequence, T item) {
    }

    private final PriorityQueue<Scheduled<T>> heap = new PriorityQueue<>(
            Comparator.<Scheduled<T>, Instant>comparing(Scheduled::dueAt).thenComparingLong(Scheduled::sequence));
    private long sequence;

    public synchronized void schedule(T item, Instant dueAt) {
        heap.add(new Scheduled<>(dueAt, sequence++, item));
    }

    /** Removes and returns everything due at or before {@code now}, earliest first. */
    public synchronized List<T> pollDue(Instant now) {
        List<T> due = new ArrayList<>();
        while (!heap.isEmpty() && !heap.peek().dueAt().isAfter(now)) {
            due.add(heap.poll().item());
        }
        return due;
    }

    public synchronized Optional<Instant> nextDueAt() {
        return Optional.ofNullable(heap.peek()).map(Scheduled::dueAt);
    }

    public synchronized int size() {
        return heap.size();
    }
}
