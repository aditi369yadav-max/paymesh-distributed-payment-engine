package io.paymesh.core.payment;

import io.paymesh.domain.payment.PaymentStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** All SQL for payments, their idempotency records and their events. */
@Repository
class PaymentStore {

    private static final String SELECT =
            "SELECT p.id, p.public_id, p.user_id, p.payer_account_id, p.payee_account_id, "
            + "payer.public_id AS payer_public_id, payee.public_id AS payee_public_id, "
            + "payee.owner_user_id AS payee_owner_id, p.amount_minor, p.currency, p.status, "
            + "p.failure_code, p.version, p.created_at "
            + "FROM payment_transactions p "
            + "JOIN accounts payer ON payer.id = p.payer_account_id "
            + "JOIN accounts payee ON payee.id = p.payee_account_id ";

    record IdempotencyRecord(String requestHash, String resourceId) {
    }

    private final JdbcClient jdbc;

    PaymentStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Fails with a duplicate-key error if this user already used the key for this operation. */
    void claimKey(long userId, String operation, String key, String requestHash, String resourceId) {
        jdbc.sql("INSERT INTO idempotency_records (user_id, operation, idem_key, request_hash, resource_id) "
                        + "VALUES (?, ?, ?, ?, ?)")
                .params(userId, operation, key, requestHash, resourceId)
                .update();
    }

    Optional<IdempotencyRecord> findKey(long userId, String operation, String key) {
        return jdbc.sql("SELECT request_hash, resource_id FROM idempotency_records "
                        + "WHERE user_id = ? AND operation = ? AND idem_key = ?")
                .params(userId, operation, key)
                .query((rs, row) -> new IdempotencyRecord(rs.getString("request_hash"), rs.getString("resource_id")))
                .optional();
    }

    void insert(String publicId, long userId, long payerId, long payeeId, long amountMinor, String currency,
            PaymentStatus status, String failureCode) {
        boolean pending = status == PaymentStatus.PENDING;
        jdbc.sql("INSERT INTO payment_transactions (public_id, user_id, payer_account_id, payee_account_id, "
                        + "amount_minor, currency, status, failure_code, hold_active, next_action_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, IF(?, CURRENT_TIMESTAMP(6), NULL))")
                .params(publicId, userId, payerId, payeeId, amountMinor, currency, status.name(), failureCode,
                        pending, pending)
                .update();
    }

    Optional<Payment> find(String publicId) {
        return jdbc.sql(SELECT + "WHERE p.public_id = ?").param(publicId).query(PaymentStore::map).optional();
    }

    /** Locks the payment row until the transaction ends. Take this before any balance lock. */
    Optional<Payment> lock(String publicId) {
        return jdbc.sql(SELECT + "WHERE p.public_id = ? FOR UPDATE OF p")
                .param(publicId)
                .query(PaymentStore::map)
                .optional();
    }

    /** Optimistic check on version, so a stale writer fails loudly instead of overwriting. */
    void updateStatus(Payment payment, PaymentStatus next, String failureCode) {
        boolean keepsHold = next == PaymentStatus.PENDING
                || next == PaymentStatus.PROCESSING
                || next == PaymentStatus.UNKNOWN;
        int rows = jdbc.sql("UPDATE payment_transactions SET status = ?, failure_code = ?, hold_active = ?, "
                        + "next_action_at = IF(?, next_action_at, NULL), lease_until = IF(?, lease_until, NULL), "
                        + "version = version + 1 WHERE id = ? AND version = ?")
                .params(next.name(), failureCode, keepsHold, keepsHold, keepsHold, payment.id(), payment.version())
                .update();
        if (rows != 1) {
            throw new OptimisticLockingFailureException("payment changed concurrently: " + payment.publicId());
        }
    }

    private static final String DUE = "status = '%s' AND next_action_at <= CURRENT_TIMESTAMP(6) "
            + "AND (lease_until IS NULL OR lease_until < CURRENT_TIMESTAMP(6))";
    private static final String ABANDONED = "status = 'PROCESSING' AND lease_until < CURRENT_TIMESTAMP(6)";

    /**
     * Locks up to {@code limit} payments that need work, skipping ones other workers hold. One query
     * per status so each reads only the {@code (status, next_action_at)} index: a combined query
     * ordered by id made MySQL walk the whole payment history once the queue grew. Work that already
     * holds money at a bank comes first, so a long queue of new payments cannot starve it.
     */
    List<String> nextDue(String only, int limit) {
        List<String> found = new ArrayList<>();
        for (String condition : List.of(ABANDONED, DUE.formatted("UNKNOWN"), DUE.formatted("PENDING"))) {
            if (found.size() == limit) {
                break;
            }
            String sql = "SELECT public_id FROM payment_transactions "
                    + (only == null ? "FORCE INDEX (ix_payments_due) " : "")
                    + "WHERE " + condition
                    + (only == null ? " ORDER BY next_action_at" : " AND public_id = ?")
                    + " LIMIT " + (limit - found.size()) + " FOR UPDATE SKIP LOCKED";
            JdbcClient.StatementSpec statement = jdbc.sql(sql);
            if (only != null) {
                statement = statement.param(only);
            }
            found.addAll(statement.query(String.class).list());
        }
        return found;
    }

    void lease(String paymentId, Duration duration) {
        jdbc.sql("UPDATE payment_transactions SET lease_until = "
                        + "TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(6)) WHERE public_id = ?")
                .params(duration.toNanos() / 1_000, paymentId)
                .update();
    }

    /** The same, for a whole batch in one statement. */
    void lease(List<String> paymentIds, Duration duration) {
        List<Object> params = new ArrayList<>();
        params.add(duration.toNanos() / 1_000);
        params.addAll(paymentIds);
        jdbc.sql("UPDATE payment_transactions SET lease_until = TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(6)) "
                        + "WHERE public_id IN (" + String.join(",", Collections.nCopies(paymentIds.size(), "?")) + ")")
                .params(params)
                .update();
    }

    /** Releases the lease and says when to look again. */
    void schedule(String paymentId, Duration delay, int checkCount) {
        jdbc.sql("UPDATE payment_transactions SET lease_until = NULL, check_count = ?, "
                        + "next_action_at = TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(6)) WHERE public_id = ?")
                .params(checkCount, delay.toNanos() / 1_000, paymentId)
                .update();
    }

    int checkCount(String paymentId) {
        return jdbc.sql("SELECT check_count FROM payment_transactions WHERE public_id = ?")
                .param(paymentId)
                .query(Integer.class)
                .single();
    }

    /** Marks a payment for a human without changing its state. */
    void flag(String paymentId, String code) {
        jdbc.sql("UPDATE payment_transactions SET failure_code = ? WHERE public_id = ?")
                .params(code, paymentId)
                .update();
    }

    /** Newest first. Exactly one of the owner filters is applied, or none for operations staff. */
    List<Payment> list(Long payerUserId, Long payeeUserId, long before, int limit) {
        if (payerUserId != null) {
            return page("WHERE p.user_id = ? AND p.id < ?", limit, payerUserId, before);
        }
        if (payeeUserId != null) {
            return page("WHERE payee.owner_user_id = ? AND p.id < ?", limit, payeeUserId, before);
        }
        return page("WHERE p.id < ?", limit, before);
    }

    private List<Payment> page(String where, int limit, Object... filters) {
        Object[] params = new Object[filters.length + 1];
        System.arraycopy(filters, 0, params, 0, filters.length);
        params[filters.length] = limit;
        return jdbc.sql(SELECT + where + " ORDER BY p.id DESC LIMIT ?")
                .params(params)
                .query(PaymentStore::map)
                .list();
    }

    /** Outbox row, committed together with the change it announces. */
    void event(String type, String paymentId, int version) {
        jdbc.sql("INSERT INTO outbox_events (event_id, topic, event_type, aggregate_id, aggregate_version, payload) "
                        + "VALUES (?, 'paymesh.payments.v1', ?, ?, ?, JSON_OBJECT('paymentId', ?))")
                .params(UUID.randomUUID().toString(), type, paymentId, version, paymentId)
                .update();
    }

    boolean markReconciled(String paymentId) {
        return jdbc.sql("UPDATE payment_transactions SET reconciled_at = CURRENT_TIMESTAMP(6) "
                        + "WHERE public_id = ? AND reconciled_at IS NULL")
                .param(paymentId)
                .update() == 1;
    }

    void reconciledEvent(String paymentId) {
        jdbc.sql("INSERT INTO outbox_events (event_id, topic, event_type, aggregate_id, aggregate_version, payload) "
                        + "SELECT ?, 'paymesh.reconciliation.v1', 'PaymentReconciled', public_id, version, "
                        + "JSON_OBJECT('paymentId', public_id) FROM payment_transactions WHERE public_id = ?")
                .params(UUID.randomUUID().toString(), paymentId)
                .update();
    }

    private static Payment map(ResultSet rs, int row) throws SQLException {
        long payeeOwner = rs.getLong("payee_owner_id");
        Long payeeOwnerId = rs.wasNull() ? null : payeeOwner;
        Instant createdAt = rs.getTimestamp("created_at").toInstant();
        return new Payment(
                rs.getLong("id"), rs.getString("public_id"), rs.getLong("user_id"),
                rs.getLong("payer_account_id"), rs.getLong("payee_account_id"),
                rs.getString("payer_public_id"), rs.getString("payee_public_id"), payeeOwnerId,
                rs.getLong("amount_minor"), rs.getString("currency"),
                PaymentStatus.valueOf(rs.getString("status")), rs.getString("failure_code"),
                rs.getInt("version"), createdAt);
    }
}
