package io.paymesh.domain.payment;

/**
 * Decides what may happen next. The safety rule lives here: another provider is tried only when
 * the previous one certainly did not and will not move the money.
 */
public record OutcomePolicy(int maxAttempts) {

    public enum NextStep { CAPTURE, FAIL, RETRY_OTHER_PROVIDER, VERIFY, VOID_REFERENCE, WAIT }

    public OutcomePolicy {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be at least 1");
        }
    }

    public NextStep afterAttempt(AttemptOutcome outcome, int attemptNo) {
        return switch (outcome) {
            case SUCCESS -> NextStep.CAPTURE;
            case DECLINED -> NextStep.FAIL;
            case REJECTED, NOT_SENT -> retryOrFail(attemptNo);
            case UNKNOWN -> NextStep.VERIFY;
        };
    }

    public NextStep afterVerification(ProviderState state, int attemptNo) {
        return switch (state) {
            case SUCCEEDED -> NextStep.CAPTURE;
            case DECLINED -> NextStep.FAIL;
            case NOT_FOUND -> NextStep.VOID_REFERENCE;
            case VOIDED -> retryOrFail(attemptNo);
            case PENDING, UNREACHABLE -> NextStep.WAIT;
        };
    }

    private NextStep retryOrFail(int attemptNo) {
        return attemptNo < maxAttempts ? NextStep.RETRY_OTHER_PROVIDER : NextStep.FAIL;
    }
}
