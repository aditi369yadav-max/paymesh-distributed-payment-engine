package io.paymesh.domain.ledger;

public class InsufficientFundsException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public InsufficientFundsException(long available, long required) {
        super("insufficient funds: available " + available + ", required " + required);
    }
}
