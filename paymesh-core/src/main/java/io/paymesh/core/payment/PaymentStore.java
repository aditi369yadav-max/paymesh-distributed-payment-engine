package io.paymesh.core.payment;

import io.paymesh.domain.payment.PaymentStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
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
                        + "version = version + 1 WHERE id = ? AND version = ?")
                .params(next.name(), failureCode, keepsHold, payment.id(), payment.version())
                .update();
        if (rows != 1) {
            throw new OptimisticLockingFailureException("payment changed concurrently: " + payment.publicId());
        }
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
