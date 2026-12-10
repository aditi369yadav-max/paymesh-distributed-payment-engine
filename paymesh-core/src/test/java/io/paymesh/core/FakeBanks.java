package io.paymesh.core;

import io.paymesh.core.provider.ProviderGateway;
import io.paymesh.domain.payment.AttemptOutcome;
import io.paymesh.domain.payment.ProviderState;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Scriptable banks, so each failure can be produced on demand. Unscripted charges succeed. */
public class FakeBanks implements ProviderGateway {

    /** What the caller is told, and separately what the bank really recorded. */
    private record Script(AttemptOutcome told, ProviderState recorded, boolean crash) {
    }

    private record Taken(String provider, long amountMinor) {
    }

    private final Map<String, Taken> taken = new ConcurrentHashMap<>();
    private final Queue<Script> scripts = new ConcurrentLinkedQueue<>();
    private final Map<String, ProviderState> books = new ConcurrentHashMap<>();
    public final List<String> charged = new CopyOnWriteArrayList<>();
    public final List<String> providersCalled = new CopyOnWriteArrayList<>();
    public volatile boolean statusUnreachable;
    public volatile boolean allUnhealthy;
    /** Charges for these payments return only once enough of them are in progress together. */
    public final Set<String> meetingPayments = ConcurrentHashMap.newKeySet();
    private volatile CyclicBarrier meeting;

    public void willWaitForEachOther(List<String> paymentIds) {
        meetingPayments.addAll(paymentIds);
        meeting = new CyclicBarrier(paymentIds.size());
    }

    public void willAnswer(AttemptOutcome told, ProviderState recorded) {
        scripts.add(new Script(told, recorded, false));
    }

    /** The bank takes the money and the worker dies before hearing about it. */
    public void willCrashAfterSucceeding() {
        scripts.add(new Script(AttemptOutcome.UNKNOWN, ProviderState.SUCCEEDED, true));
    }

    public void clear() {
        scripts.clear();
        books.clear();
        taken.clear();
        charged.clear();
        providersCalled.clear();
        statusUnreachable = false;
        allUnhealthy = false;
        meetingPayments.clear();
    }

    public void changeSettledAmount(String reference, long amountMinor) {
        taken.computeIfPresent(reference, (r, t) -> new Taken(t.provider(), amountMinor));
    }

    public void forget(String reference) {
        taken.remove(reference);
    }

    @Override
    public Optional<List<Settlement>> settlements(String provider) {
        return Optional.of(taken.entrySet().stream()
                .filter(e -> e.getValue().provider().equals(provider))
                .map(e -> new Settlement(e.getKey(), e.getValue().amountMinor(), "INR", Instant.now()))
                .toList());
    }

    @Override
    public boolean tamperSettlement(String provider, String reference, long amountMinor) {
        changeSettledAmount(reference, amountMinor);
        return true;
    }

    @Override
    public ChargeResult charge(String provider, String reference, long amountMinor, String currency) {
        charged.add(reference);
        providersCalled.add(provider);
        if (meetingPayments.contains(reference.substring(0, reference.lastIndexOf('-')))) {
            try {
                meeting.await(10, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException("the other charges never started", e);
            }
        }
        Script script = scripts.poll();
        if (script == null) {
            script = new Script(AttemptOutcome.SUCCESS, ProviderState.SUCCEEDED, false);
        }
        if (script.recorded() != null) {
            books.put(reference, script.recorded());
        }
        if (script.recorded() == ProviderState.SUCCEEDED) {
            taken.put(reference, new Taken(provider, amountMinor));
        }
        if (script.crash()) {
            throw new IllegalStateException("simulated crash");
        }
        return new ChargeResult(script.told(), null);
    }

    @Override
    public ProviderState status(String provider, String reference) {
        return statusUnreachable ? ProviderState.UNREACHABLE : books.getOrDefault(reference, ProviderState.NOT_FOUND);
    }

    @Override
    public ProviderState voidReference(String provider, String reference) {
        ProviderState existing = books.putIfAbsent(reference, ProviderState.VOIDED);
        return existing == null ? ProviderState.VOIDED : existing;
    }

    @Override
    public boolean healthy(String provider) {
        return !allUnhealthy;
    }

    @Override
    public boolean injectFailure(String provider, String mode) {
        return true;
    }

    @Override
    public boolean recover(String provider) {
        return true;
    }

    @Override
    public boolean reset() {
        return true;
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        FakeBanks fakeBanks() {
            return new FakeBanks();
        }
    }
}
