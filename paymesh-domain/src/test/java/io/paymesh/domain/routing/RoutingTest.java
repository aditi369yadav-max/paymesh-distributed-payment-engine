package io.paymesh.domain.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RoutingTest {

    private static ProviderSnapshot provider(String code, double success, double latency, int weight) {
        return new ProviderSnapshot(code, true, true, true, success, latency, weight, 100, 10_000);
    }

    private final List<ProviderSnapshot> banks = List.of(
            provider("ALPHA", 0.90, 300, 50),
            provider("BETA", 0.99, 800, 30),
            provider("GAMMA", 0.80, 50, 20));

    private static List<String> codes(List<ProviderSnapshot> providers) {
        return providers.stream().map(ProviderSnapshot::code).toList();
    }

    @Test
    void roundRobinRotates() {
        RoutingStrategy strategy = RoutingStrategies.roundRobin();
        assertEquals(List.of("ALPHA", "BETA", "GAMMA"), codes(strategy.order(banks)));
        assertEquals(List.of("BETA", "GAMMA", "ALPHA"), codes(strategy.order(banks)));
        assertEquals(List.of("GAMMA", "ALPHA", "BETA"), codes(strategy.order(banks)));
        assertEquals("ALPHA", strategy.order(banks).getFirst().code());
        assertTrue(strategy.order(List.of()).isEmpty());
    }

    @Test
    void rankedStrategies() {
        assertEquals(List.of("GAMMA", "ALPHA", "BETA"), codes(RoutingStrategies.lowestLatency().order(banks)));
        assertEquals(List.of("BETA", "ALPHA", "GAMMA"), codes(RoutingStrategies.highestSuccessRate().order(banks)));
        // scores: GAMMA 0.762, ALPHA 0.692, BETA 0.550
        assertEquals(List.of("GAMMA", "ALPHA", "BETA"), codes(RoutingStrategies.healthBased().order(banks)));
    }

    @Test
    void weightedSplitFollowsWeights() {
        RoutingStrategy strategy = RoutingStrategies.weighted(new Random(7));
        Map<String, Integer> primary = new HashMap<>();
        int runs = 100_000;
        for (int i = 0; i < runs; i++) {
            List<ProviderSnapshot> order = strategy.order(banks);
            assertEquals(3, order.size());
            primary.merge(order.getFirst().code(), 1, Integer::sum);
        }
        assertEquals(0.50, primary.get("ALPHA") / (double) runs, 0.01);
        assertEquals(0.30, primary.get("BETA") / (double) runs, 0.01);
        assertEquals(0.20, primary.get("GAMMA") / (double) runs, 0.01);
    }

    @Test
    void zeroWeightIsDrained() {
        List<ProviderSnapshot> list = List.of(provider("ALPHA", 1, 1, 0), provider("BETA", 1, 1, 1));
        assertEquals(List.of("BETA"), codes(RoutingStrategies.weighted(new Random(1)).order(list)));
        assertTrue(RoutingStrategies.weighted(new Random(1)).order(List.of(list.getFirst())).isEmpty());
    }

    @Test
    void routerExcludesIneligibleProviders() {
        List<ProviderSnapshot> list = List.of(
                new ProviderSnapshot("DISABLED", false, true, true, 1, 1, 1, 100, 10_000),
                new ProviderSnapshot("DOWN", true, false, true, 1, 1, 1, 100, 10_000),
                new ProviderSnapshot("OPEN", true, true, false, 1, 1, 1, 100, 10_000),
                new ProviderSnapshot("SMALL", true, true, true, 1, 1, 1, 100, 499),
                new ProviderSnapshot("TRIED", true, true, true, 1, 1, 1, 100, 10_000),
                new ProviderSnapshot("OK", true, true, true, 1, 1, 1, 500, 500));
        ProviderRouter router = new ProviderRouter(RoutingStrategies.lowestLatency());
        assertEquals(List.of("OK"), codes(router.rank(500, Set.of("TRIED"), list)));
    }
}
