package io.paymesh.core.routing;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.paymesh.core.provider.ProviderGateway;
import io.paymesh.domain.payment.AttemptOutcome;
import io.paymesh.domain.routing.ProviderRouter;
import io.paymesh.domain.routing.ProviderSnapshot;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Chooses providers from their configuration, health, circuit state and recent behaviour. */
@Service
public class ProviderRouting {

    public record ProviderView(
            String code, String name, boolean enabled, boolean healthy, String circuit,
            int weight, long minAmountMinor, long maxAmountMinor) {
    }

    public record ProviderMetrics(String code, int samples, double successRate, double averageLatencyMs) {
    }

    private record Config(String code, String name, boolean enabled, int weight, long min, long max) {
    }

    private static final CircuitBreakerConfig BREAKER = CircuitBreakerConfig.custom()
            .slidingWindowSize(20)
            .minimumNumberOfCalls(5)
            .failureRateThreshold(50)
            .waitDurationInOpenState(Duration.ofSeconds(10))
            .permittedNumberOfCallsInHalfOpenState(3)
            .automaticTransitionFromOpenToHalfOpenEnabled(true)
            .build();

    private final JdbcClient jdbc;
    private final ProviderGateway gateway;
    private final Map<String, CircuitBreaker> breakers = new ConcurrentHashMap<>();
    private final Map<String, RollingStats> stats = new ConcurrentHashMap<>();
    private final Map<String, Boolean> health = new ConcurrentHashMap<>();
    private final ProviderRouter router = new ProviderRouter(StrategyName.HEALTH_BASED.create());
    private volatile StrategyName strategy = StrategyName.HEALTH_BASED;

    private final MeterRegistry meters;

    ProviderRouting(JdbcClient jdbc, ProviderGateway gateway, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.gateway = gateway;
        this.meters = meters;
    }

    /** Provider codes that may take this amount, best first. */
    public List<String> rank(long amountMinor, Set<String> alreadyTried) {
        List<ProviderSnapshot> snapshots = configured().stream().map(c -> {
            RollingStats.Summary s = statsFor(c.code()).summary();
            CircuitBreaker.State state = breaker(c.code()).getState();
            boolean closed = state != CircuitBreaker.State.OPEN && state != CircuitBreaker.State.FORCED_OPEN;
            return new ProviderSnapshot(c.code(), c.enabled(), healthy(c.code()), closed,
                    s.successRate(), s.averageLatencyMs(), c.weight(), c.min(), c.max());
        }).toList();
        return router.rank(amountMinor, alreadyTried, snapshots).stream().map(ProviderSnapshot::code).toList();
    }

    /** False means do not call: the circuit is open. */
    public boolean tryAcquire(String code) {
        return breaker(code).tryAcquirePermission();
    }

    /** Records one call that was permitted by {@link #tryAcquire}. A decline is a working provider. */
    public void observe(String code, AttemptOutcome outcome, Duration took) {
        long nanos = took.toNanos();
        if (outcome == AttemptOutcome.SUCCESS || outcome == AttemptOutcome.DECLINED) {
            breaker(code).onSuccess(nanos, TimeUnit.NANOSECONDS);
        } else {
            breaker(code).onError(nanos, TimeUnit.NANOSECONDS, new IllegalStateException(outcome.name()));
        }
        statsFor(code).add(outcome == AttemptOutcome.SUCCESS, took.toMillis());
        meters.timer("paymesh.provider.calls", "provider", code, "outcome", outcome.name()).record(took);
    }

    public void refreshHealth() {
        for (String code : knownCodes()) {
            health.put(code, gateway.healthy(code));
            breaker(code);   // so its metrics exist before the first payment
        }
    }

    /** Without the database, keep checking the banks already seen: their health must not freeze. */
    private Collection<String> knownCodes() {
        try {
            return configured().stream().map(Config::code).toList();
        } catch (DataAccessException unavailable) {
            if (breakers.isEmpty()) {
                throw unavailable;
            }
            return List.copyOf(breakers.keySet());
        }
    }

    public List<ProviderView> providers() {
        return configured().stream()
                .map(c -> new ProviderView(c.code(), c.name(), c.enabled(), healthy(c.code()),
                        breaker(c.code()).getState().name(), c.weight(), c.min(), c.max()))
                .toList();
    }

    public List<ProviderMetrics> metrics() {
        return configured().stream().map(c -> {
            RollingStats.Summary s = statsFor(c.code()).summary();
            return new ProviderMetrics(c.code(), s.samples(), s.successRate(), s.averageLatencyMs());
        }).toList();
    }

    public StrategyName strategy() {
        return strategy;
    }

    public void setStrategy(StrategyName next) {
        router.setStrategy(next.create());
        strategy = next;
    }

    /** Forgets everything learned about the providers. */
    public void reset() {
        breakers.values().forEach(CircuitBreaker::reset);
        stats.values().forEach(RollingStats::clear);
        health.clear();
    }

    private boolean healthy(String code) {
        return health.getOrDefault(code, true);
    }

    private CircuitBreaker breaker(String code) {
        return breakers.computeIfAbsent(code, c -> {
            CircuitBreaker breaker = CircuitBreaker.of(c, BREAKER);
            Gauge.builder("paymesh.provider.circuit.open", breaker,
                            b -> b.getState() == CircuitBreaker.State.OPEN ? 1 : 0)
                    .tag("provider", c)
                    .register(meters);
            Gauge.builder("paymesh.provider.healthy", this, routing -> routing.healthy(c) ? 1 : 0)
                    .tag("provider", c)
                    .register(meters);
            // Prometheus cannot see the first increase of a series that did not exist before it
            for (AttemptOutcome outcome : AttemptOutcome.values()) {
                meters.timer("paymesh.provider.calls", "provider", c, "outcome", outcome.name());
            }
            return breaker;
        });
    }

    private RollingStats statsFor(String code) {
        return stats.computeIfAbsent(code, c -> new RollingStats(50));
    }

    private List<Config> configured() {
        return jdbc.sql("SELECT code, display_name, enabled, weight, min_amount_minor, max_amount_minor "
                        + "FROM payment_providers ORDER BY code")
                .query((rs, row) -> new Config(rs.getString("code"), rs.getString("display_name"),
                        rs.getBoolean("enabled"), rs.getInt("weight"), rs.getLong("min_amount_minor"),
                        rs.getLong("max_amount_minor")))
                .list();
    }
}
