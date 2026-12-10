package io.paymesh.domain.ledger;

import java.util.Objects;

/**
 * Rules for one balance row, as an immutable value. Thread safety is the database's job: callers
 * load this under {@code SELECT ... FOR UPDATE}, apply changes, and write the result back.
 *
 * <p>To capture a held payment, {@link #release} first and then {@link #apply}, and persist both
 * in one UPDATE. Debiting first would count the same money twice and be refused.
 */
public record BalanceState(EntrySide normalSide, boolean allowNegative, long posted, long held) {

    public BalanceState {
        Objects.requireNonNull(normalSide, "normalSide");
        if (held < 0) {
            throw new IllegalStateException("held amount cannot be negative");
        }
        if (!allowNegative && Math.subtractExact(posted, held) < 0) {
            throw new InsufficientFundsException(posted, held);
        }
    }

    public long available() {
        return Math.subtractExact(posted, held);
    }

    public BalanceState hold(long amount) {
        requirePositive(amount);
        if (!allowNegative && amount > available()) {
            throw new InsufficientFundsException(available(), amount);
        }
        return new BalanceState(normalSide, allowNegative, posted, Math.addExact(held, amount));
    }

    public BalanceState release(long amount) {
        requirePositive(amount);
        if (amount > held) {
            throw new IllegalStateException("releasing " + amount + " but only " + held + " is held");
        }
        return new BalanceState(normalSide, allowNegative, posted, held - amount);
    }

    public BalanceState apply(EntrySide side, long amount) {
        requirePositive(amount);
        long next = side == normalSide ? Math.addExact(posted, amount) : Math.subtractExact(posted, amount);
        if (!allowNegative && next < held) {
            throw new InsufficientFundsException(available(), amount);
        }
        return new BalanceState(normalSide, allowNegative, next, held);
    }

    private static void requirePositive(long amount) {
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be positive: " + amount);
        }
    }
}
