package io.paymesh.core.routing;

import java.util.ArrayDeque;
import java.util.Deque;

/** The last N calls to one provider. In memory: it starts empty after a restart. */
final class RollingStats {

    record Summary(int samples, double successRate, double averageLatencyMs) {
    }

    private record Sample(boolean success, long latencyMs) {
    }

    private final int capacity;
    private final Deque<Sample> window = new ArrayDeque<>();

    RollingStats(int capacity) {
        this.capacity = capacity;
    }

    synchronized void add(boolean success, long latencyMs) {
        if (window.size() == capacity) {
            window.removeFirst();
        }
        window.addLast(new Sample(success, latencyMs));
    }

    /** With no samples a provider looks perfect, so that it gets tried. */
    synchronized Summary summary() {
        if (window.isEmpty()) {
            return new Summary(0, 1.0, 0);
        }
        double successes = window.stream().filter(Sample::success).count();
        double latency = window.stream().mapToLong(Sample::latencyMs).average().orElse(0);
        return new Summary(window.size(), successes / window.size(), latency);
    }

    synchronized void clear() {
        window.clear();
    }
}
