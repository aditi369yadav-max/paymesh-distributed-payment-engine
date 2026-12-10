package io.paymesh.core.payment;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.paymesh.core.account.AccountService;
import io.paymesh.core.ledger.LedgerService;
import io.paymesh.core.platform.error.ApiException;
import io.paymesh.domain.ledger.Journal;
import io.paymesh.domain.money.Money;
import io.paymesh.domain.payment.PaymentStatus;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Moves an accepted payment to its result. Each method is one short transaction; none may be called
 * while a request to a bank is still open. {@link PaymentExecutor} drives these.
 */
@Service
public class PaymentSettlement {

    static final String REFERENCE_TYPE = "PAYMENT";

    private final PaymentStore store;
    private final PaymentTransactions transactions;
    private final AccountService accounts;
    private final LedgerService ledger;
    private final Counter succeeded;
    private final Counter failed;

    PaymentSettlement(PaymentStore store, PaymentTransactions transactions, AccountService accounts,
            LedgerService ledger, MeterRegistry meters) {
        this.store = store;
        this.transactions = transactions;
        this.accounts = accounts;
        this.ledger = ledger;
        this.succeeded = meters.counter("paymesh.payments.settled", "status", "SUCCESS");
        this.failed = meters.counter("paymesh.payments.settled", "status", "FAILED");
    }

    public void startProcessing(String paymentId) {
        transactions.run(() -> {
            Payment payment = lock(paymentId);
            store.updateStatus(payment, payment.status().transitionTo(PaymentStatus.PROCESSING), null);
            store.event("PaymentProcessing", paymentId, payment.version() + 1);
            return null;
        });
    }

    /** Releases the hold and moves the money, atomically. */
    public void capture(String paymentId) {
        transactions.run(() -> {
            Payment payment = lock(paymentId);
            PaymentStatus next = payment.status().transitionTo(PaymentStatus.SUCCESS);
            Journal journal = Journal.capture(paymentId, payment.payerAccountId(), payment.payeeAccountId(),
                    Money.of(payment.amountMinor(), payment.currency()));
            ledger.postReleasingHold(journal, REFERENCE_TYPE, payment.payerAccountId(), payment.amountMinor());
            store.updateStatus(payment, next, null);
            store.event("PaymentSucceeded", paymentId, payment.version() + 1);
            countAfterCommit(succeeded);
            return null;
        });
    }

    /** Releases the hold. No ledger entry is written, because no money moved. */
    public void fail(String paymentId, String failureCode) {
        transactions.run(() -> {
            Payment payment = lock(paymentId);
            PaymentStatus next = payment.status().transitionTo(PaymentStatus.FAILED);
            AccountService.LockedBalance balance = accounts.lockBalance(payment.payerAccountId());
            accounts.saveBalance(payment.payerAccountId(), balance.state().release(payment.amountMinor()));
            store.updateStatus(payment, next, failureCode);
            store.event("PaymentFailed", paymentId, payment.version() + 1);
            countAfterCommit(failed);
            return null;
        });
    }

    /** Announces, once, that the bank's records agree with ours about this payment. */
    public void markReconciled(String paymentId) {
        transactions.run(() -> {
            if (store.markReconciled(paymentId)) {
                store.reconciledEvent(paymentId);
            }
            return null;
        });
    }

    /** A rolled-back attempt must not show up in the numbers. */
    private static void countAfterCommit(Counter counter) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                counter.increment();
            }
        });
    }

    private Payment lock(String paymentId) {
        return store.lock(paymentId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "PAYMENT_NOT_FOUND", "No such payment"));
    }
}
