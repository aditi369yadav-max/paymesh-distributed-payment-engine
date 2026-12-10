package io.paymesh.core.simulation;

import io.paymesh.core.account.AccountService;
import io.paymesh.core.ledger.LedgerService;
import io.paymesh.core.platform.audit.AuditLog;
import io.paymesh.core.platform.error.ApiException;
import io.paymesh.domain.ledger.Journal;
import io.paymesh.domain.money.Money;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Puts pretend money into a wallet. A reference credits at most once, however often it is sent. */
@Service
public class FundingService {

    public static final String SYSTEM_CASH_ID = "00000000-0000-0000-0000-000000000001";
    private static final String REFERENCE_TYPE = "FUNDING";

    public record Result(String transactionId, boolean replayed) {
    }

    private final AccountService accounts;
    private final LedgerService ledger;
    private final AuditLog audit;
    private final TransactionTemplate transaction;

    FundingService(AccountService accounts, LedgerService ledger, AuditLog audit,
            PlatformTransactionManager transactionManager) {
        this.accounts = accounts;
        this.ledger = ledger;
        this.audit = audit;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public Result fund(String accountId, long amountMinor, String reference, long actorUserId) {
        AccountService.Account wallet = accounts.require(accountId);
        AccountService.Account cash = accounts.require(SYSTEM_CASH_ID);
        if (wallet.id() == cash.id()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Cannot fund the cash account");
        }
        Journal journal = Journal.funding(reference, cash.id(), wallet.id(), Money.of(amountMinor, wallet.currency()));
        try {
            String id = transaction.execute(status -> {
                String posted = ledger.post(journal, REFERENCE_TYPE);
                audit.record(actorUserId, "FUND_ACCOUNT", "ACCOUNT", wallet.publicId());
                return posted;
            });
            return new Result(id, false);
        } catch (DataIntegrityViolationException e) {
            LedgerService.JournalView original = ledger
                    .findByReference(REFERENCE_TYPE, reference, Journal.Kind.FUNDING)
                    .orElseThrow(() -> e);
            boolean sameRequest = original.entries().stream()
                    .anyMatch(line -> line.accountId().equals(wallet.publicId()) && line.amountMinor() == amountMinor);
            if (!sameRequest) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "REFERENCE_REUSED",
                        "That reference was used for a different funding");
            }
            return new Result(original.transactionId(), true);
        }
    }
}
