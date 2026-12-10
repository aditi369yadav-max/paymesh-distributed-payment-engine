package io.paymesh.domain.payment;

/** What we know after one charge call to a provider. */
public enum AttemptOutcome {
    /** Provider confirmed the charge. */
    SUCCESS,
    /** The payment itself was refused. */
    DECLINED,
    /** Provider states it did not process the request. */
    REJECTED,
    /** The request provably never left (connect refused, circuit open). */
    NOT_SENT,
    /** Anything else: money may or may not have moved. */
    UNKNOWN
}
