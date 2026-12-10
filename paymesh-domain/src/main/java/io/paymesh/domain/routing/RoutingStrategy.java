package io.paymesh.domain.routing;

import java.util.List;

/** Orders eligible providers: the first is the primary, the rest are the failover order. */
public interface RoutingStrategy {

    List<ProviderSnapshot> order(List<ProviderSnapshot> eligible);
}
