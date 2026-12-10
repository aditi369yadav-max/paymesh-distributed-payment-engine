package io.paymesh.domain.payment;

/** Answer to a status check (or void) for one provider reference. */
public enum ProviderState {
    SUCCEEDED,
    DECLINED,
    /** Provider has never seen the reference. A late arrival is still possible. */
    NOT_FOUND,
    /** Provider guarantees the reference will never be processed. */
    VOIDED,
    PENDING,
    UNREACHABLE
}
