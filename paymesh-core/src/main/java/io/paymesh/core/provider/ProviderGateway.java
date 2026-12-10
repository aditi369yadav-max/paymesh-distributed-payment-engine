package io.paymesh.core.provider;

import io.paymesh.domain.payment.AttemptOutcome;
import io.paymesh.domain.payment.ProviderState;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Core's view of the banks. No method here may be called inside a database transaction. */
public interface ProviderGateway {

    record ChargeResult(AttemptOutcome outcome, String errorCode) {
    }

    /** One line of a bank's settlement report. */
    record Settlement(String reference, long amountMinor, String currency, Instant settledAt) {
    }

    /** Everything the bank says it took, or empty if it did not answer. */
    Optional<List<Settlement>> settlements(String provider);

    ChargeResult charge(String provider, String reference, long amountMinor, String currency);

    ProviderState status(String provider, String reference);

    ProviderState voidReference(String provider, String reference);

    boolean healthy(String provider);

    /** Simulation controls. Return false if the simulator could not be told. */
    boolean injectFailure(String provider, String mode);

    boolean recover(String provider);

    boolean reset();

    /** Makes the simulated bank report a different amount, to show reconciliation catching it. */
    boolean tamperSettlement(String provider, String reference, long amountMinor);
}
