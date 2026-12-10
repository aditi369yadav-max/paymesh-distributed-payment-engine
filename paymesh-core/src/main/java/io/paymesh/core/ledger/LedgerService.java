package io.paymesh.core.ledger;

import io.paymesh.core.account.AccountService;
import io.paymesh.core.platform.error.ApiException;
import io.paymesh.domain.ledger.Journal;
import io.paymesh.domain.ledger.Posting;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** The only writer of the ledger tables. */
@Service
public class LedgerService {

    public record StatementLine(
            long entryId, String transactionId, String kind, String side,
            long amountMinor, String currency, Instant createdAt) {
    }

    public record EntryLine(String accountId, String side, long amountMinor) {
    }

    public record JournalView(
            String transactionId, String kind, String referenceType, String referenceId,
            String currency, Instant createdAt, List<EntryLine> entries) {
    }

    private final JdbcClient jdbc;
    private final AccountService accounts;

    LedgerService(JdbcClient jdbc, AccountService accounts) {
        this.jdbc = jdbc;
        this.accounts = accounts;
    }

    /**
     * Posts a journal and moves the balances in one transaction. Balance rows are locked first and
     * in ascending id order, which both prevents overspending and rules out lock cycles.
     *
     * @return the public id of the new ledger transaction
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public String post(Journal journal, String referenceType) {
        return write(journal, referenceType, null, 0);
    }

    /** Like {@link #post}, first releasing a hold on one account so the held money can be spent. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public String postReleasingHold(Journal journal, String referenceType, long heldAccountId, long heldMinor) {
        return write(journal, referenceType, heldAccountId, heldMinor);
    }

    private String write(Journal journal, String referenceType, Long heldAccountId, long heldMinor) {
        String currency = journal.postings().getFirst().amount().currency();

        Map<Long, AccountService.LockedBalance> balances = new TreeMap<>();
        journal.postings().stream().map(Posting::accountId).sorted().distinct()
                .forEach(id -> balances.put(id, accounts.lockBalance(id)));

        if (heldAccountId != null) {
            AccountService.LockedBalance held = balances.get(heldAccountId);
            balances.put(heldAccountId, new AccountService.LockedBalance(
                    held.accountId(), held.currency(), held.active(), held.state().release(heldMinor)));
        }

        for (Posting posting : journal.postings()) {
            AccountService.LockedBalance current = balances.get(posting.accountId());
            if (!current.currency().equals(currency)) {
                throw new ApiException(HttpStatus.CONFLICT, "CURRENCY_MISMATCH", "Account currency differs");
            }
            if (!current.active()) {
                throw new ApiException(HttpStatus.CONFLICT, "ACCOUNT_FROZEN", "Account is frozen");
            }
            balances.put(posting.accountId(), new AccountService.LockedBalance(
                    current.accountId(), current.currency(), true,
                    current.state().apply(posting.side(), posting.amount().minorUnits())));
        }

        String publicId = UUID.randomUUID().toString();
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO ledger_transactions (public_id, kind, reference_type, reference_id, currency) "
                        + "VALUES (?, ?, ?, ?, ?)")
                .params(publicId, journal.kind().name(), referenceType, journal.referenceId(), currency)
                .update(key);
        long transactionId = key.getKey().longValue();

        int line = 1;
        for (Posting posting : journal.postings()) {
            jdbc.sql("INSERT INTO ledger_entries (ledger_transaction_id, line_no, account_id, side, amount_minor) "
                            + "VALUES (?, ?, ?, ?, ?)")
                    .params(transactionId, line++, posting.accountId(), posting.side().name(),
                            posting.amount().minorUnits())
                    .update();
        }
        balances.forEach((id, locked) -> accounts.saveBalance(id, locked.state()));

        // outbox row commits or rolls back with the money; the relay arrives in a later phase
        jdbc.sql("INSERT INTO outbox_events (event_id, topic, event_type, aggregate_id, aggregate_version, payload) "
                        + "VALUES (?, 'paymesh.ledger.v1', 'LedgerEntryCreated', ?, 0, "
                        + "JSON_OBJECT('transactionId', ?, 'kind', ?, 'referenceId', ?))")
                .params(UUID.randomUUID().toString(), journal.referenceId(), publicId,
                        journal.kind().name(), journal.referenceId())
                .update();
        return publicId;
    }

    public Optional<JournalView> findByReference(String referenceType, String referenceId, Journal.Kind kind) {
        return jdbc.sql("SELECT public_id FROM ledger_transactions "
                        + "WHERE reference_type = ? AND reference_id = ? AND kind = ?")
                .params(referenceType, referenceId, kind.name())
                .query(String.class)
                .optional()
                .map(this::journal);
    }

    public JournalView journal(String publicId) {
        List<EntryLine> entries = jdbc.sql("SELECT a.public_id AS account_id, e.side, e.amount_minor "
                        + "FROM ledger_entries e "
                        + "JOIN ledger_transactions t ON t.id = e.ledger_transaction_id "
                        + "JOIN accounts a ON a.id = e.account_id "
                        + "WHERE t.public_id = ? ORDER BY e.line_no")
                .param(publicId)
                .query((rs, row) -> new EntryLine(
                        rs.getString("account_id"), rs.getString("side"), rs.getLong("amount_minor")))
                .list();
        return jdbc.sql("SELECT public_id, kind, reference_type, reference_id, currency, created_at "
                        + "FROM ledger_transactions WHERE public_id = ?")
                .param(publicId)
                .query((rs, row) -> new JournalView(
                        rs.getString("public_id"), rs.getString("kind"), rs.getString("reference_type"),
                        rs.getString("reference_id"), rs.getString("currency"),
                        rs.getTimestamp("created_at").toInstant(), entries))
                .optional()
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "TRANSACTION_NOT_FOUND", "No such ledger transaction"));
    }

    /** Newest first, keyset paginated: pass the last entry id seen as {@code before}. */
    public List<StatementLine> statement(long accountId, long before, int limit) {
        return jdbc.sql("SELECT e.id, t.public_id, t.kind, e.side, e.amount_minor, t.currency, e.created_at "
                        + "FROM ledger_entries e JOIN ledger_transactions t ON t.id = e.ledger_transaction_id "
                        + "WHERE e.account_id = ? AND e.id < ? ORDER BY e.id DESC LIMIT ?")
                .params(accountId, before, limit)
                .query((rs, row) -> new StatementLine(
                        rs.getLong("id"), rs.getString("public_id"), rs.getString("kind"), rs.getString("side"),
                        rs.getLong("amount_minor"), rs.getString("currency"),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
    }
}
