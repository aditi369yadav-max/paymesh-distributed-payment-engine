package io.paymesh.core.payment;

import io.paymesh.core.account.AccountService;
import io.paymesh.core.auth.Role;
import io.paymesh.core.auth.User;
import io.paymesh.core.ledger.LedgerService;
import io.paymesh.core.platform.audit.AuditLog;
import io.paymesh.core.platform.error.ApiException;
import io.paymesh.domain.idempotency.RequestFingerprint;
import io.paymesh.domain.ledger.Journal;
import io.paymesh.domain.money.Money;
import io.paymesh.domain.payment.PaymentStatus;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** What clients can ask for. Execution against a bank lives in {@link PaymentSettlement}. */
@Service
public class PaymentService {

    private static final String CREATE = "CREATE_PAYMENT";
    private static final String REFUND = "REFUND_PAYMENT";

    public record Result(Payment payment, boolean replayed) {
    }

    private final PaymentStore store;
    private final PaymentTransactions transactions;
    private final AccountService accounts;
    private final LedgerService ledger;
    private final AuditLog audit;
    private final AttemptStore attemptStore;

    PaymentService(PaymentStore store, PaymentTransactions transactions, AccountService accounts,
            LedgerService ledger, AuditLog audit, AttemptStore attemptStore) {
        this.store = store;
        this.transactions = transactions;
        this.accounts = accounts;
        this.ledger = ledger;
        this.audit = audit;
        this.attemptStore = attemptStore;
    }

    /** Accepts a payment and reserves the money. The same key never creates a second payment. */
    public Result create(User user, String payerId, String payeeId, long amountMinor, String currency, String key) {
        String hash = RequestFingerprint.of(payerId, payeeId, Long.toString(amountMinor), currency);
        String paymentId = UUID.randomUUID().toString();

        return once(user, CREATE, key, hash, () -> {
            // claimed first: a simultaneous duplicate blocks here until we commit or roll back
            store.claimKey(user.getId(), CREATE, key, hash, paymentId);

            AccountService.Account payer = accounts.require(payerId);
            if (!user.getId().equals(payer.ownerUserId())) {
                throw new ApiException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", "No such account");
            }
            AccountService.Account payee = accounts.require(payeeId);
            if (payee.id() == payer.id() || payee.ownerUserId() == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAYEE", "That account cannot be paid");
            }
            Money amount = Money.of(amountMinor, currency);
            if (!payer.currency().equals(currency) || !payee.currency().equals(currency)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CURRENCY_MISMATCH", "Account currency differs");
            }

            AccountService.LockedBalance balance = accounts.lockBalance(payer.id());
            if (!balance.active()) {
                throw new ApiException(HttpStatus.CONFLICT, "ACCOUNT_FROZEN", "Account is frozen");
            }
            boolean covered = balance.state().available() >= amount.minorUnits();
            PaymentStatus status = PaymentStatus.CREATED.transitionTo(
                    covered ? PaymentStatus.PENDING : PaymentStatus.FAILED);
            store.insert(paymentId, user.getId(), payer.id(), payee.id(), amount.minorUnits(), currency,
                    status, covered ? null : "INSUFFICIENT_FUNDS");
            if (covered) {
                accounts.saveBalance(payer.id(), balance.state().hold(amount.minorUnits()));
            }
            store.event("PaymentCreated", paymentId, 0);
            if (!covered) {
                store.event("PaymentFailed", paymentId, 0);
            }
            return paymentId;
        });
    }

    /** Full refund, moved from the payee back to the payer inside PayMesh. */
    public Result refund(User user, String paymentId, String key) {
        Payment existing = require(paymentId);
        boolean staff = isStaff(user);
        if (!staff && !user.getId().equals(existing.payeeOwnerId())) {
            throw notFound();
        }
        String hash = RequestFingerprint.of(paymentId);

        return once(user, REFUND, key, hash, () -> {
            store.claimKey(user.getId(), REFUND, key, hash, paymentId);
            Payment payment = store.lock(paymentId).orElseThrow(PaymentService::notFound);
            PaymentStatus next = payment.status().transitionTo(PaymentStatus.REFUNDED);
            ledger.post(Journal.refund(paymentId, payment.payerAccountId(), payment.payeeAccountId(),
                    Money.of(payment.amountMinor(), payment.currency())), PaymentSettlement.REFERENCE_TYPE);
            store.updateStatus(payment, next, null);
            audit.record(user.getId(), "REFUND_PAYMENT", "PAYMENT", paymentId);
            return paymentId;
        });
    }

    public Payment get(User user, String paymentId) {
        Payment payment = require(paymentId);
        boolean party = user.getId().equals(payment.userId()) || user.getId().equals(payment.payeeOwnerId());
        if (!party && !isStaff(user)) {
            throw notFound();
        }
        return payment;
    }

    /** Which banks were tried. For operations staff. */
    public List<Attempt> attempts(String paymentId) {
        return attemptStore.of(require(paymentId).id());
    }

    public List<Payment> history(User user, long before, int limit) {
        Long payer = user.getRole() == Role.CUSTOMER ? user.getId() : null;
        Long payee = user.getRole() == Role.MERCHANT ? user.getId() : null;
        if (payer == null && payee == null && !isStaff(user)) {
            return List.of();
        }
        return store.list(payer, payee, before, limit);
    }

    /** Runs the work, or, if the key was already used, returns what it produced the first time. */
    private Result once(User user, String operation, String key, String hash, Supplier<String> work) {
        try {
            String id = transactions.run(work);
            return new Result(require(id), false);
        } catch (DataIntegrityViolationException e) {
            PaymentStore.IdempotencyRecord original =
                    store.findKey(user.getId(), operation, key).orElseThrow(() -> e);
            if (!original.requestHash().equals(hash)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "IDEMPOTENCY_KEY_REUSED",
                        "That Idempotency-Key was used for a different request");
            }
            return new Result(require(original.resourceId()), true);
        }
    }

    private Payment require(String paymentId) {
        return store.find(paymentId).orElseThrow(PaymentService::notFound);
    }

    private static boolean isStaff(User user) {
        return user.getRole() == Role.ADMIN || user.getRole() == Role.OPERATOR;
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "PAYMENT_NOT_FOUND", "No such payment");
    }
}
