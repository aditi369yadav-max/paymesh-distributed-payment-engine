package io.paymesh.simulator;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.random.RandomGenerator;

/**
 * One simulated bank. Charges are kept in memory, so restarting the simulator forgets them.
 * A reference is processed at most once, and a voided reference is never processed.
 */
public final class Bank {

    public enum State { SUCCEEDED, DECLINED, REJECTED, VOIDED, NOT_FOUND }

    public record Behaviour(
            double successRate,
            long latencyMs,
            double timeoutProbability,
            double failureProbability,
            boolean available,
            long minAmountMinor,
            long maxAmountMinor,
            long hangMs) {

        public Behaviour {
            if (!probability(successRate) || !probability(timeoutProbability) || !probability(failureProbability)
                    || latencyMs < 0 || hangMs < 0 || minAmountMinor < 1 || maxAmountMinor < minAmountMinor) {
                throw new IllegalArgumentException("invalid behaviour");
            }
        }

        private static boolean probability(double p) {
            return p >= 0 && p <= 1;
        }
    }

    /** How to answer: wait {@code delayMs}, then return {@code state} or, if {@code error}, an HTTP 500. */
    public record Reply(State state, long delayMs, boolean error) {
    }

    /** DOWN refuses new charges, TIMEOUT processes but answers too late, ERROR fails without processing. */
    public enum Failure { DOWN, TIMEOUT, ERROR }

    public record Settlement(String reference, long amountMinor, String currency, Instant settledAt) {
    }

    private final ConcurrentHashMap<String, Settlement> settled = new ConcurrentHashMap<>();
    private final Behaviour normal;
    private final RandomGenerator random;
    private final ConcurrentHashMap<String, State> charges = new ConcurrentHashMap<>();
    private volatile Behaviour behaviour;

    public Bank(Behaviour normal, RandomGenerator random) {
        this.normal = normal;
        this.behaviour = normal;
        this.random = random;
    }

    public Reply charge(String reference, long amountMinor) {
        Behaviour b = behaviour;
        State known = charges.get(reference);
        if (known != null) {
            return new Reply(known, b.latencyMs(), false);
        }
        if (!b.available() || amountMinor < b.minAmountMinor() || amountMinor > b.maxAmountMinor()) {
            return new Reply(State.REJECTED, b.latencyMs(), false);
        }
        if (random.nextDouble() < b.failureProbability()) {
            return new Reply(State.NOT_FOUND, b.latencyMs(), true);
        }
        State decided = charges.computeIfAbsent(reference,
                r -> random.nextDouble() < b.successRate() ? State.SUCCEEDED : State.DECLINED);
        if (decided == State.SUCCEEDED) {
            settled.putIfAbsent(reference, new Settlement(reference, amountMinor, "INR", Instant.now()));
        }
        boolean hang = random.nextDouble() < b.timeoutProbability();
        return new Reply(decided, hang ? b.hangMs() : b.latencyMs(), false);
    }

    public State status(String reference) {
        return charges.getOrDefault(reference, State.NOT_FOUND);
    }

    /** Fences an unseen reference. An already decided charge cannot be voided; its result is returned. */
    public State voidReference(String reference) {
        State existing = charges.putIfAbsent(reference, State.VOIDED);
        return existing == null ? State.VOIDED : existing;
    }

    public boolean available() {
        return behaviour.available();
    }

    public void configure(Behaviour next) {
        this.behaviour = next;
    }

    public void fail(Failure failure) {
        Behaviour b = normal;
        configure(new Behaviour(b.successRate(), b.latencyMs(),
                failure == Failure.TIMEOUT ? 1 : b.timeoutProbability(),
                failure == Failure.ERROR ? 1 : b.failureProbability(),
                failure != Failure.DOWN,
                b.minAmountMinor(), b.maxAmountMinor(), b.hangMs()));
    }

    public void recover() {
        configure(normal);
    }

    /** What this bank says it has taken. */
    public List<Settlement> settlements() {
        return List.copyOf(settled.values());
    }

    /** Falsifies a record, so that reconciliation has something to find. */
    public boolean tamper(String reference, long amountMinor) {
        return settled.computeIfPresent(reference,
                (r, s) -> new Settlement(r, amountMinor, s.currency(), s.settledAt())) != null;
    }
}
