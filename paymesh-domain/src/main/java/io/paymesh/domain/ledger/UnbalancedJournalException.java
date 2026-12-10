package io.paymesh.domain.ledger;

public class UnbalancedJournalException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public UnbalancedJournalException(String message) {
        super(message);
    }
}
