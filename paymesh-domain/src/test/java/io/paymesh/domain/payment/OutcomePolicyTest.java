package io.paymesh.domain.payment;

import static io.paymesh.domain.payment.OutcomePolicy.NextStep.CAPTURE;
import static io.paymesh.domain.payment.OutcomePolicy.NextStep.FAIL;
import static io.paymesh.domain.payment.OutcomePolicy.NextStep.RETRY_OTHER_PROVIDER;
import static io.paymesh.domain.payment.OutcomePolicy.NextStep.VERIFY;
import static io.paymesh.domain.payment.OutcomePolicy.NextStep.VOID_REFERENCE;
import static io.paymesh.domain.payment.OutcomePolicy.NextStep.WAIT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;

class OutcomePolicyTest {

    private final OutcomePolicy policy = new OutcomePolicy(3);

    @Test
    void ambiguousOutcomeIsVerifiedAndNeverRetriedBlindly() {
        for (int attempt = 1; attempt <= 5; attempt++) {
            assertEquals(VERIFY, policy.afterAttempt(AttemptOutcome.UNKNOWN, attempt));
        }
    }

    @Test
    void notFoundMustBeVoidedBeforeAnotherProviderIsTried() {
        assertEquals(VOID_REFERENCE, policy.afterVerification(ProviderState.NOT_FOUND, 1));
        assertEquals(RETRY_OTHER_PROVIDER, policy.afterVerification(ProviderState.VOIDED, 1));
    }

    @Test
    void onlyVoidedAllowsFailoverAfterVerification() {
        for (ProviderState state : ProviderState.values()) {
            if (state != ProviderState.VOIDED) {
                assertNotEquals(RETRY_OTHER_PROVIDER, policy.afterVerification(state, 1), state.name());
            }
        }
        assertEquals(WAIT, policy.afterVerification(ProviderState.UNREACHABLE, 3));
        assertEquals(WAIT, policy.afterVerification(ProviderState.PENDING, 3));
    }

    @Test
    void definitiveResults() {
        assertEquals(CAPTURE, policy.afterAttempt(AttemptOutcome.SUCCESS, 1));
        assertEquals(FAIL, policy.afterAttempt(AttemptOutcome.DECLINED, 1));
        assertEquals(RETRY_OTHER_PROVIDER, policy.afterAttempt(AttemptOutcome.NOT_SENT, 2));
        assertEquals(RETRY_OTHER_PROVIDER, policy.afterAttempt(AttemptOutcome.REJECTED, 2));
        assertEquals(FAIL, policy.afterAttempt(AttemptOutcome.NOT_SENT, 3));
    }
}
