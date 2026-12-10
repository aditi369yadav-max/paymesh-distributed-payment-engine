package io.paymesh.domain.payment;

public class IllegalStateTransitionException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public IllegalStateTransitionException(PaymentStatus from, PaymentStatus to) {
        super("illegal payment transition " + from + " -> " + to);
    }
}
