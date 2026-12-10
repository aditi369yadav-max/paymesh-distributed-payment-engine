package io.paymesh.core.provider;

import io.paymesh.domain.payment.AttemptOutcome;
import io.paymesh.domain.payment.ProviderState;

/** Core's view of the banks. No method here may be called inside a database transaction. */
public interface ProviderGateway {

    record ChargeResult(AttemptOutcome outcome, String errorCode) {
    }

    ChargeResult charge(String provider, String reference, long amountMinor, String currency);

    ProviderState status(String provider, String reference);

    ProviderState voidReference(String provider, String reference);

    boolean healthy(String provider);

    /** Simulation controls. Return false if the simulator could not be told. */
    boolean injectFailure(String provider, String mode);

    boolean recover(String provider);

    boolean reset();
}
