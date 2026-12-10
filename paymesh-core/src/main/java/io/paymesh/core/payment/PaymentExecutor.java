package io.paymesh.core.payment;

import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.paymesh.core.provider.ProviderGateway;
import io.paymesh.core.routing.ProviderRouting;
import io.paymesh.domain.algorithms.Backoff;
import io.paymesh.domain.payment.AttemptOutcome;
import io.paymesh.domain.payment.OutcomePolicy;
import io.paymesh.domain.payment.PaymentStatus;
import io.paymesh.domain.payment.ProviderState;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

/**
 * Takes due payments and drives them to a result. Pattern for every step: a short transaction to
 * record the intent, the bank call with no transaction open, a second transaction for the answer.
 * The second one first checks that nobody else moved the payment on in the meantime.
 */
@Service
public class PaymentExecutor {

    private static final Logger log = LoggerFactory.getLogger(PaymentExecutor.class);
    private static final int MAX_WAITS_FOR_PROVIDER = 10;
    private static final int CHECKS_BEFORE_REVIEW = 20;

    private record Charge(String provider, String reference, int attemptNo, long amountMinor, String currency) {
    }

    private final PaymentStore store;
    private final AttemptStore attempts;
    private final PaymentTransactions transactions;
    private final PaymentSettlement settlement;
    private final ProviderRouting routing;
    private final ProviderGateway gateway;
    private final ExecutionProperties properties;
    private final OutcomePolicy policy;
    private final Backoff backoff;
    private final Semaphore slots;
    private final Timer claimTime;
    private final DistributionSummary claimSize;
    private final Timer stepTime;
    private final ExecutorService workers;

    PaymentExecutor(PaymentStore store, AttemptStore attempts, PaymentTransactions transactions,
            PaymentSettlement settlement, ProviderRouting routing, ProviderGateway gateway,
            ExecutionProperties properties, MeterRegistry meters) {
        this.store = store;
        this.attempts = attempts;
        this.transactions = transactions;
        this.settlement = settlement;
        this.routing = routing;
        this.gateway = gateway;
        this.properties = properties;
        this.policy = new OutcomePolicy(properties.maxAttempts());
        this.backoff = new Backoff(properties.retryDelay(), properties.maxDelay());
        this.slots = new Semaphore(properties.concurrency());
        this.claimTime = meters.timer("paymesh.execution.claim");
        this.claimSize = meters.summary("paymesh.execution.claim.size");
        this.stepTime = meters.timer("paymesh.execution.step");
        this.workers = Executors.newFixedThreadPool(properties.concurrency(),
                Thread.ofPlatform().name("payment-worker-", 1).factory());
    }

    /**
     * Hands due payments to free workers and returns at once. It claims as many as there are free
     * workers in one transaction: one at a time, claiming itself became the limit under load. Nothing
     * is claimed without a worker for it, so no lease runs down while a payment waits in a queue.
     */
    public int dispatchDue() {
        int free = slots.drainPermits();
        if (free == 0) {
            return 0;
        }
        int started = 0;
        try {
            Timer.Sample sample = Timer.start();
            List<String> claimed = claim(null, free);
            if (!claimed.isEmpty()) {
                sample.stop(claimTime);
                claimSize.record(claimed.size());
            }
            for (String paymentId : claimed) {
                workers.execute(() -> {
                    try {
                        stepTime.record(() -> step(paymentId));
                    } finally {
                        slots.release();
                    }
                });
                started++;
            }
        } finally {
            slots.release(free - started);
        }
        return started;
    }

    /** Lets calls in progress finish. Anything cut off is recovered when its lease expires. */
    @PreDestroy
    void shutdown() throws InterruptedException {
        workers.shutdown();
        if (!workers.awaitTermination(10, TimeUnit.SECONDS)) {
            workers.shutdownNow();
        }
    }

    /** One step each for up to a batch of due payments, on the calling thread. Used by tests. */
    public int runDue() {
        int done = 0;
        while (done < properties.batchSize()) {
            List<String> next = claim(null, 1);
            if (next.isEmpty()) {
                break;
            }
            step(next.getFirst());
            done++;
        }
        return done;
    }

    /** One step for one payment, if it is due and nobody else holds it. */
    public boolean runOne(String paymentId) {
        List<String> claimed = claim(paymentId, 1);
        claimed.forEach(this::step);
        return !claimed.isEmpty();
    }

    private List<String> claim(String only, int limit) {
        return transactions.run(() -> {
            List<String> ids = store.nextDue(only, limit);
            if (!ids.isEmpty()) {
                store.lease(ids, properties.lease());
            }
            return ids;
        });
    }

    private void step(String paymentId) {
        try (var ignored = MDC.putCloseable("paymentId", paymentId)) {
            Payment payment = store.find(paymentId).orElseThrow();
            switch (payment.status()) {
                case PENDING -> charge(paymentId);
                case UNKNOWN -> verify(payment);
                case PROCESSING -> abandon(paymentId);   // its lease ran out: the worker died
                default -> { }
            }
        } catch (RuntimeException e) {
            // nothing is lost: the lease expires and the payment is picked up again
            log.error("execution step failed for payment {}", paymentId, e);
        }
    }

    private void charge(String paymentId) {
        Charge charge = transactions.run(() -> prepare(paymentId));
        if (charge == null) {
            return;
        }
        ProviderGateway.ChargeResult result;
        Long latencyMs = null;
        if (routing.tryAcquire(charge.provider())) {
            long started = System.nanoTime();
            result = gateway.charge(
                    charge.provider(), charge.reference(), charge.amountMinor(), charge.currency());
            Duration took = Duration.ofNanos(System.nanoTime() - started);
            routing.observe(charge.provider(), result.outcome(), took);
            latencyMs = took.toMillis();
        } else {
            result = new ProviderGateway.ChargeResult(AttemptOutcome.NOT_SENT, "CIRCUIT_OPEN");
        }
        record(paymentId, charge, result, latencyMs);
    }

    /** Picks a provider and writes the attempt down. Returns null if there is nothing to send. */
    private Charge prepare(String paymentId) {
        Payment payment = store.lock(paymentId).orElseThrow();
        if (payment.status() != PaymentStatus.PENDING) {
            return null;
        }
        List<Attempt> past = attempts.of(payment.id());
        List<String> ranked = routing.rank(payment.amountMinor(),
                past.stream().map(Attempt::provider).collect(Collectors.toSet()));
        if (ranked.isEmpty()) {
            int waits = store.checkCount(paymentId) + 1;
            if (waits > MAX_WAITS_FOR_PROVIDER) {
                settlement.fail(paymentId, "NO_PROVIDER_AVAILABLE");
            } else {
                store.schedule(paymentId, delay(waits), waits);
            }
            return null;
        }
        int attemptNo = past.size() + 1;
        String reference = paymentId + "-" + attemptNo;
        attempts.start(payment.id(), attemptNo, ranked.get(0), reference);
        settlement.startProcessing(paymentId);
        store.lease(paymentId, properties.lease());
        return new Charge(ranked.get(0), reference, attemptNo, payment.amountMinor(), payment.currency());
    }

    private void record(String paymentId, Charge charge, ProviderGateway.ChargeResult result, Long latencyMs) {
        transactions.run(() -> {
            Payment payment = store.lock(paymentId).orElseThrow();
            if (payment.status() != PaymentStatus.PROCESSING || !isLive(payment, charge.reference())) {
                return null;   // recovery took over; it will ask the bank
            }
            AttemptOutcome outcome = result.outcome();
            attempts.finish(charge.reference(), outcome.name(), result.errorCode(), latencyMs);
            switch (policy.afterAttempt(outcome, charge.attemptNo())) {
                case CAPTURE -> settlement.capture(paymentId);
                case FAIL -> settlement.fail(paymentId,
                        outcome == AttemptOutcome.DECLINED ? "DECLINED" : "PROVIDERS_EXHAUSTED");
                case RETRY_OTHER_PROVIDER -> backToPending(payment, charge.attemptNo());
                case VERIFY -> {
                    store.updateStatus(payment, payment.status().transitionTo(PaymentStatus.UNKNOWN), null);
                    store.schedule(paymentId, delay(1), 0);
                }
                default -> throw new IllegalStateException("unexpected step after a charge");
            }
            return null;
        });
    }

    /** Asks the bank what happened. If it never saw the charge, voids it before anyone else tries. */
    private void verify(Payment payment) {
        Attempt live = attempts.of(payment.id()).stream()
                .filter(a -> a.outcome().equals("UNKNOWN"))
                .findFirst()
                .orElseThrow();
        ProviderState state = gateway.status(live.provider(), live.reference());
        if (policy.afterVerification(state, live.attemptNo()) == OutcomePolicy.NextStep.VOID_REFERENCE) {
            state = gateway.voidReference(live.provider(), live.reference());
        }
        resolve(payment.publicId(), live, state);
    }

    private void resolve(String paymentId, Attempt live, ProviderState state) {
        transactions.run(() -> {
            Payment payment = store.lock(paymentId).orElseThrow();
            if (payment.status() != PaymentStatus.UNKNOWN || !isLive(payment, live.reference())) {
                return null;
            }
            switch (policy.afterVerification(state, live.attemptNo())) {
                case CAPTURE -> {
                    attempts.finish(live.reference(), "SUCCESS", null, null);
                    settlement.capture(paymentId);
                }
                case FAIL -> {
                    boolean declined = state == ProviderState.DECLINED;
                    attempts.finish(live.reference(), declined ? "DECLINED" : "VOIDED", null, null);
                    settlement.fail(paymentId, declined ? "DECLINED" : "PROVIDERS_EXHAUSTED");
                }
                case RETRY_OTHER_PROVIDER -> {
                    attempts.finish(live.reference(), "VOIDED", null, null);
                    backToPending(payment, live.attemptNo());
                }
                // still unclear: keep the money held and ask again later, for as long as it takes
                case WAIT, VOID_REFERENCE, VERIFY -> {
                    int checks = store.checkCount(paymentId) + 1;
                    store.schedule(paymentId, delay(checks), checks);
                    if (checks >= CHECKS_BEFORE_REVIEW) {
                        store.flag(paymentId, "NEEDS_REVIEW");
                    }
                }
            }
            return null;
        });
    }

    private void abandon(String paymentId) {
        transactions.run(() -> {
            Payment payment = store.lock(paymentId).orElseThrow();
            if (payment.status() != PaymentStatus.PROCESSING) {
                return null;
            }
            attempts.of(payment.id()).stream()
                    .filter(a -> a.outcome().equals("IN_FLIGHT"))
                    .forEach(a -> attempts.finish(a.reference(), "UNKNOWN", "WORKER_LOST", null));
            store.updateStatus(payment, payment.status().transitionTo(PaymentStatus.UNKNOWN), null);
            store.schedule(paymentId, Duration.ZERO, 0);
            return null;
        });
    }

    private void backToPending(Payment payment, int attemptNo) {
        store.updateStatus(payment, payment.status().transitionTo(PaymentStatus.PENDING), null);
        store.schedule(payment.publicId(), delay(attemptNo), 0);
    }

    private boolean isLive(Payment payment, String reference) {
        return attempts.of(payment.id()).stream().anyMatch(a -> a.reference().equals(reference)
                && (a.outcome().equals("IN_FLIGHT") || a.outcome().equals("UNKNOWN")));
    }

    private Duration delay(int attempt) {
        return backoff.delay(attempt, ThreadLocalRandom.current());
    }
}
