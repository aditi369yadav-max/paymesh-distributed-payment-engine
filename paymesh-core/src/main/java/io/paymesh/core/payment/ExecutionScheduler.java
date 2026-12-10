package io.paymesh.core.payment;

import io.paymesh.core.routing.ProviderRouting;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** The clock. Tests switch it off and drive {@link PaymentExecutor} themselves. */
@Component
@ConditionalOnProperty(name = "paymesh.execution.enabled", havingValue = "true", matchIfMissing = true)
class ExecutionScheduler {

    private final PaymentExecutor executor;
    private final ProviderRouting routing;

    ExecutionScheduler(PaymentExecutor executor, ProviderRouting routing) {
        this.executor = executor;
        this.routing = routing;
    }

    @Scheduled(fixedDelayString = "PT0.1S")
    void execute() {
        executor.dispatchDue();
    }

    @Scheduled(fixedDelayString = "PT5S")
    void checkHealth() {
        routing.refreshHealth();
    }
}
