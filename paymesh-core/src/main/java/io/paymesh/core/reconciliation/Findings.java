package io.paymesh.core.reconciliation;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The checks. Every one is a read-only query; nothing here repairs anything. */
@Repository
class Findings {

    record Finding(String type, String resourceType, String resourceId, String message) {
    }

    private static final String PAYMENT_JOURNAL =
            "SELECT 1 FROM ledger_transactions t WHERE t.reference_type = 'PAYMENT' AND t.reference_id = p.public_id";

    private final JdbcClient jdbc;

    Findings(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Checks that need only our own books. */
    List<Finding> internal() {
        List<Finding> found = new ArrayList<>();
        add(found, "UNBALANCED_JOURNAL", "JOURNAL", "debits and credits differ",
                "SELECT t.public_id FROM ledger_transactions t "
                + "JOIN ledger_entries e ON e.ledger_transaction_id = t.id GROUP BY t.id, t.public_id "
                + "HAVING SUM(CASE e.side WHEN 'DEBIT' THEN e.amount_minor ELSE -e.amount_minor END) <> 0");
        add(found, "DUPLICATE_ENTRY", "JOURNAL", "the same account is posted twice on one side",
                "SELECT DISTINCT t.public_id FROM ledger_transactions t "
                + "JOIN ledger_entries e ON e.ledger_transaction_id = t.id "
                + "GROUP BY t.id, t.public_id, e.account_id, e.side HAVING COUNT(*) > 1");
        add(found, "MISSING_LEDGER_ENTRY", "PAYMENT", "money should have moved but there is no capture",
                "SELECT p.public_id FROM payment_transactions p "
                + "WHERE p.status IN ('SUCCESS', 'REFUNDED', 'REVERSED') "
                + "AND NOT EXISTS (" + PAYMENT_JOURNAL + " AND t.kind = 'CAPTURE')");
        add(found, "MISSING_LEDGER_ENTRY", "PAYMENT", "refunded without a refund journal",
                "SELECT p.public_id FROM payment_transactions p WHERE p.status = 'REFUNDED' "
                + "AND NOT EXISTS (" + PAYMENT_JOURNAL + " AND t.kind = 'REFUND')");
        add(found, "UNEXPECTED_LEDGER_ENTRY", "PAYMENT", "ledger shows money moved for an unfinished or failed payment",
                "SELECT p.public_id FROM payment_transactions p "
                + "WHERE p.status IN ('CREATED', 'PENDING', 'PROCESSING', 'UNKNOWN', 'FAILED') "
                + "AND EXISTS (" + PAYMENT_JOURNAL + ")");
        add(found, "AMOUNT_MISMATCH", "PAYMENT", "ledger amount differs from the payment",
                "SELECT DISTINCT p.public_id FROM payment_transactions p "
                + "JOIN ledger_transactions t ON t.reference_type = 'PAYMENT' AND t.reference_id = p.public_id "
                + "JOIN ledger_entries e ON e.ledger_transaction_id = t.id "
                + "GROUP BY p.id, p.public_id, p.amount_minor, t.id "
                + "HAVING SUM(CASE e.side WHEN 'DEBIT' THEN e.amount_minor ELSE 0 END) <> p.amount_minor");
        add(found, "BALANCE_DRIFT", "ACCOUNT", "stored balance differs from the ledger",
                "SELECT a.public_id FROM accounts a "
                + "JOIN account_balances b ON b.account_id = a.id "
                + "LEFT JOIN ledger_entries e ON e.account_id = a.id "
                + "GROUP BY a.id, a.public_id, a.normal_side, b.posted_minor "
                + "HAVING b.posted_minor <> COALESCE(SUM("
                + "CASE WHEN e.side = a.normal_side THEN e.amount_minor ELSE -e.amount_minor END), 0)");
        add(found, "ORPHAN_HOLD", "ACCOUNT", "held amount differs from the payments holding it",
                "SELECT a.public_id FROM accounts a JOIN account_balances b ON b.account_id = a.id "
                + "WHERE b.held_minor <> (SELECT COALESCE(SUM(p.amount_minor), 0) FROM payment_transactions p "
                + "WHERE p.payer_account_id = a.id AND p.hold_active)");
        add(found, "STATUS_MISMATCH", "PAYMENT", "marked successful with no successful bank attempt",
                "SELECT p.public_id FROM payment_transactions p WHERE p.status = 'SUCCESS' "
                + "AND NOT EXISTS (SELECT 1 FROM payment_attempts a "
                + "WHERE a.payment_id = p.id AND a.outcome = 'SUCCESS')");
        return found;
    }

    /**
     * Checks against what the banks reported. A missing record is only reported for a bank that
     * answered, and only for successes completed before we asked it.
     */
    List<Finding> againstBanks(Set<String> answered, Timestamp askedAt) {
        List<Finding> found = new ArrayList<>();
        String settled = "FROM provider_settlement_records s "
                + "JOIN payment_attempts a ON a.provider_reference = s.provider_reference "
                + "AND a.provider_id = s.provider_id "
                + "JOIN payment_transactions p ON p.id = a.payment_id ";
        add(found, "AMOUNT_MISMATCH", "PAYMENT", "the bank settled a different amount",
                "SELECT p.public_id " + settled + "WHERE s.amount_minor <> p.amount_minor");
        add(found, "STATUS_MISMATCH", "PAYMENT", "the bank took money for an attempt we treat as not charged",
                "SELECT DISTINCT p.public_id " + settled
                + "WHERE a.outcome IN ('DECLINED', 'REJECTED', 'NOT_SENT', 'VOIDED') OR p.status = 'FAILED'");
        add(found, "UNKNOWN_SETTLEMENT", "SETTLEMENT", "the bank reports a charge we never sent",
                "SELECT s.provider_reference FROM provider_settlement_records s "
                + "WHERE NOT EXISTS (SELECT 1 FROM payment_attempts a "
                + "WHERE a.provider_reference = s.provider_reference AND a.provider_id = s.provider_id)");
        for (String provider : answered) {
            jdbc.sql("SELECT p.public_id FROM payment_attempts a "
                            + "JOIN payment_transactions p ON p.id = a.payment_id "
                            + "JOIN payment_providers v ON v.id = a.provider_id "
                            + "WHERE v.code = ? AND a.outcome = 'SUCCESS' AND a.completed_at < ? "
                            + "AND NOT EXISTS (SELECT 1 FROM provider_settlement_records s "
                            + "WHERE s.provider_id = a.provider_id AND s.provider_reference = a.provider_reference)")
                    .params(provider, askedAt)
                    .query(String.class)
                    .list()
                    .forEach(id -> found.add(new Finding("MISSING_SETTLEMENT", "PAYMENT", id,
                            "we count a success the bank has no record of")));
        }
        return found;
    }

    /** Successful payments not yet announced whose bank record agrees on the amount. */
    List<String> matchedButNotAnnounced() {
        return jdbc.sql("SELECT p.public_id FROM payment_transactions p "
                        + "JOIN payment_attempts a ON a.payment_id = p.id AND a.outcome = 'SUCCESS' "
                        + "JOIN provider_settlement_records s ON s.provider_id = a.provider_id "
                        + "AND s.provider_reference = a.provider_reference AND s.amount_minor = p.amount_minor "
                        + "WHERE p.status = 'SUCCESS' AND p.reconciled_at IS NULL ORDER BY p.id LIMIT 1000")
                .query(String.class)
                .list();
    }

    private void add(List<Finding> found, String type, String resourceType, String message, String sql) {
        jdbc.sql(sql).query(String.class).list()
                .forEach(id -> found.add(new Finding(type, resourceType, id, message)));
    }
}
