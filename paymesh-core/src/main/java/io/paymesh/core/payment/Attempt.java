package io.paymesh.core.payment;

import java.time.Instant;

/** One call to one provider. The reference is what the bank knows the charge by. */
public record Attempt(
        int attemptNo,
        String provider,
        String reference,
        String outcome,
        String errorCode,
        Integer latencyMs,
        Instant startedAt) {
}
