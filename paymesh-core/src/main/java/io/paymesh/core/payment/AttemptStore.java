package io.paymesh.core.payment;

import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class AttemptStore {

    private final JdbcClient jdbc;

    AttemptStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Written and committed before the bank is called, so a crash cannot hide the call. */
    void start(long paymentId, int attemptNo, String provider, String reference) {
        jdbc.sql("INSERT INTO payment_attempts (payment_id, attempt_no, provider_id, provider_reference) "
                        + "SELECT ?, ?, id, ? FROM payment_providers WHERE code = ?")
                .params(paymentId, attemptNo, reference, provider)
                .update();
    }

    void finish(String reference, String outcome, String errorCode, Long latencyMs) {
        jdbc.sql("UPDATE payment_attempts SET outcome = ?, error_code = COALESCE(?, error_code), "
                        + "latency_ms = COALESCE(?, latency_ms), completed_at = CURRENT_TIMESTAMP(6) "
                        + "WHERE provider_reference = ?")
                .params(outcome, errorCode, latencyMs, reference)
                .update();
    }

    List<Attempt> of(long paymentId) {
        return jdbc.sql("SELECT a.attempt_no, p.code, a.provider_reference, a.outcome, a.error_code, "
                        + "a.latency_ms, a.started_at FROM payment_attempts a "
                        + "JOIN payment_providers p ON p.id = a.provider_id "
                        + "WHERE a.payment_id = ? ORDER BY a.attempt_no")
                .param(paymentId)
                .query((rs, row) -> {
                    int latency = rs.getInt("latency_ms");
                    Integer latencyMs = rs.wasNull() ? null : latency;
                    return new Attempt(rs.getInt("attempt_no"), rs.getString("code"),
                            rs.getString("provider_reference"), rs.getString("outcome"),
                            rs.getString("error_code"), latencyMs, rs.getTimestamp("started_at").toInstant());
                })
                .list();
    }
}
