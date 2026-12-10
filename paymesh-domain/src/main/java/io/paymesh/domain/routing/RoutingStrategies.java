package io.paymesh.domain.routing;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.random.RandomGenerator;

/** The five strategies. Ties are broken by provider code so results are reproducible. */
public final class RoutingStrategies {

    private static final Comparator<ProviderSnapshot> BY_CODE = Comparator.comparing(ProviderSnapshot::code);

    private RoutingStrategies() {
    }

    /** Rotates the starting provider on every call. Thread safe. */
    public static RoutingStrategy roundRobin() {
        AtomicLong counter = new AtomicLong();
        return eligible -> {
            if (eligible.isEmpty()) {
                return List.of();
            }
            List<ProviderSnapshot> sorted = eligible.stream().sorted(BY_CODE).toList();
            int start = (int) Math.floorMod(counter.getAndIncrement(), (long) sorted.size());
            List<ProviderSnapshot> rotated = new ArrayList<>(sorted.size());
            for (int i = 0; i < sorted.size(); i++) {
                rotated.add(sorted.get((start + i) % sorted.size()));
            }
            return rotated;
        };
    }

    public static RoutingStrategy lowestLatency() {
        return eligible -> eligible.stream()
                .sorted(Comparator.comparingDouble(ProviderSnapshot::averageLatencyMs).thenComparing(BY_CODE))
                .toList();
    }

    public static RoutingStrategy highestSuccessRate() {
        return eligible -> eligible.stream()
                .sorted(Comparator.comparingDouble(ProviderSnapshot::successRate).reversed().thenComparing(BY_CODE))
                .toList();
    }

    /**
     * Picks the primary at random in proportion to weight; the others follow heaviest first.
     * Weight zero means drained: the provider is left out entirely.
     */
    public static RoutingStrategy weighted(RandomGenerator random) {
        return eligible -> {
            List<ProviderSnapshot> candidates = new ArrayList<>(eligible.stream()
                    .filter(p -> p.weight() > 0)
                    .sorted(Comparator.comparingInt(ProviderSnapshot::weight).reversed().thenComparing(BY_CODE))
                    .toList());
            if (candidates.isEmpty()) {
                return candidates;
            }
            long total = candidates.stream().mapToLong(ProviderSnapshot::weight).sum();
            long ticket = random.nextLong(total);
            int chosen = 0;
            for (long upper = candidates.get(0).weight(); ticket >= upper; upper += candidates.get(chosen).weight()) {
                chosen++;
            }
            candidates.add(0, candidates.remove(chosen));
            return candidates;
        };
    }

    /** Max-heap on a score that rewards success and penalises latency. */
    public static RoutingStrategy healthBased() {
        return eligible -> {
            PriorityQueue<ProviderSnapshot> heap = new PriorityQueue<>(Math.max(1, eligible.size()),
                    Comparator.comparingDouble(RoutingStrategies::healthScore).reversed().thenComparing(BY_CODE));
            heap.addAll(eligible);
            List<ProviderSnapshot> ordered = new ArrayList<>(heap.size());
            while (!heap.isEmpty()) {
                ordered.add(heap.poll());
            }
            return ordered;
        };
    }

    static double healthScore(ProviderSnapshot p) {
        return p.successRate() * 1000.0 / (1000.0 + p.averageLatencyMs());
    }
}
