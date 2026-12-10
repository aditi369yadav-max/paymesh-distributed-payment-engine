package io.paymesh.core.payment;

import io.paymesh.domain.payment.PaymentStatus;
import java.time.Instant;

public record Payment(
        long id,
        String publicId,
        long userId,
        long payerAccountId,
        long payeeAccountId,
        String payerPublicId,
        String payeePublicId,
        Long payeeOwnerId,
        long amountMinor,
        String currency,
        PaymentStatus status,
        String failureCode,
        int version,
        Instant createdAt) {
}
