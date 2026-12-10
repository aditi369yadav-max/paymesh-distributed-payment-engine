package io.paymesh.domain.algorithms;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;

/** FIFO hand-off with back-pressure, over the JDK's ArrayBlockingQueue. */
public final class BoundedEventQueue<T> {

    private final ArrayBlockingQueue<T> queue;

    public BoundedEventQueue(int capacity) {
        this.queue = new ArrayBlockingQueue<>(capacity);
    }

    /** @return false when full, so the producer can slow down instead of exhausting memory */
    public boolean offer(T event) {
        return queue.offer(event);
    }

    public List<T> drain(int max) {
        List<T> batch = new ArrayList<>();
        queue.drainTo(batch, max);
        return batch;
    }

    public int size() {
        return queue.size();
    }
}
