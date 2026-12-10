package io.paymesh.domain.routing;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Filters out providers that cannot take the payment, then applies the current strategy. */
public final class ProviderRouter {

    private volatile RoutingStrategy strategy;

    public ProviderRouter(RoutingStrategy strategy) {
        setStrategy(strategy);
    }

    public void setStrategy(RoutingStrategy strategy) {
        this.strategy = Objects.requireNonNull(strategy, "strategy");
    }

    public List<ProviderSnapshot> rank(long amountMinor, Set<String> alreadyTried, List<ProviderSnapshot> providers) {
        List<ProviderSnapshot> eligible = providers.stream()
                .filter(p -> !alreadyTried.contains(p.code()))
                .filter(p -> p.accepts(amountMinor))
                .toList();
        return strategy.order(eligible);
    }
}
