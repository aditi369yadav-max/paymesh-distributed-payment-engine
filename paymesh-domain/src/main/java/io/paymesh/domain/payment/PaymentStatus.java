package io.paymesh.domain.payment;

import java.util.Set;

/** Payment lifecycle. The only legal moves are the ones listed in {@link #successors()}. */
public enum PaymentStatus {
    CREATED, PENDING, PROCESSING, UNKNOWN, SUCCESS, FAILED, REVERSED, REFUNDED;

    public Set<PaymentStatus> successors() {
        return switch (this) {
            case CREATED -> Set.of(PENDING, FAILED);
            case PENDING -> Set.of(PROCESSING, FAILED);
            case PROCESSING -> Set.of(SUCCESS, FAILED, PENDING, UNKNOWN);
            case UNKNOWN -> Set.of(SUCCESS, FAILED, PENDING);
            case SUCCESS -> Set.of(REFUNDED, REVERSED);
            case FAILED, REVERSED, REFUNDED -> Set.of();
        };
    }

    public boolean canTransitionTo(PaymentStatus target) {
        return successors().contains(target);
    }

    public PaymentStatus transitionTo(PaymentStatus target) {
        if (!canTransitionTo(target)) {
            throw new IllegalStateTransitionException(this, target);
        }
        return target;
    }

    public boolean isTerminal() {
        return successors().isEmpty();
    }
}
