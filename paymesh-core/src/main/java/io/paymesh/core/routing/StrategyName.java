package io.paymesh.core.routing;

import io.paymesh.domain.routing.RoutingStrategies;
import io.paymesh.domain.routing.RoutingStrategy;
import java.util.Random;

public enum StrategyName {
    ROUND_ROBIN, LOWEST_LATENCY, HIGHEST_SUCCESS_RATE, WEIGHTED, HEALTH_BASED;

    RoutingStrategy create() {
        return switch (this) {
            case ROUND_ROBIN -> RoutingStrategies.roundRobin();
            case LOWEST_LATENCY -> RoutingStrategies.lowestLatency();
            case HIGHEST_SUCCESS_RATE -> RoutingStrategies.highestSuccessRate();
            case WEIGHTED -> RoutingStrategies.weighted(new Random());
            case HEALTH_BASED -> RoutingStrategies.healthBased();
        };
    }
}
