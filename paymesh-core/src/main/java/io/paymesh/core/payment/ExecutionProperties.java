package io.paymesh.core.payment;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** The lease must be comfortably longer than the slowest status-plus-void or charge call. */
@ConfigurationProperties("paymesh.execution")
public record ExecutionProperties(
        @DefaultValue("30s") Duration lease,
        @DefaultValue("500ms") Duration retryDelay,
        @DefaultValue("5m") Duration maxDelay,
        @DefaultValue("3") int maxAttempts,
        @DefaultValue("20") int batchSize,
        @DefaultValue("16") int concurrency) {
}
