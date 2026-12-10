package io.paymesh.domain.routing;

import java.util.Objects;

/** A provider's configuration and observed behaviour at the moment of routing. */
public record ProviderSnapshot(
        String code,
        boolean enabled,
        boolean healthy,
        boolean circuitClosed,
        double successRate,
        double averageLatencyMs,
        int weight,
        long minAmountMinor,
        long maxAmountMinor) {

    public ProviderSnapshot {
        Objects.requireNonNull(code, "code");
        if (!(successRate >= 0 && successRate <= 1) || !(averageLatencyMs >= 0) || weight < 0) {
            throw new IllegalArgumentException("invalid metrics for provider " + code);
        }
    }

    public boolean accepts(long amountMinor) {
        return enabled && healthy && circuitClosed
                && amountMinor >= minAmountMinor && amountMinor <= maxAmountMinor;
    }
}
