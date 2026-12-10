package io.paymesh.core.platform.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Work waiting to be done, read from the database each time Prometheus asks. */
@Component
class BacklogMetrics {

    BacklogMetrics(MeterRegistry meters, JdbcClient jdbc) {
        Gauge.builder("paymesh.outbox.unpublished", jdbc,
                        db -> count(db, "SELECT COUNT(*) FROM outbox_events WHERE published_at IS NULL"))
                .register(meters);
        for (String status : new String[] {"PENDING", "PROCESSING", "UNKNOWN"}) {
            Gauge.builder("paymesh.payments.unfinished", jdbc,
                            db -> count(db, "SELECT COUNT(*) FROM payment_transactions WHERE status = '" + status + "'"))
                    .tag("status", status)
                    .register(meters);
        }
        Gauge.builder("paymesh.reconciliation.mismatches", jdbc,
                        db -> count(db, "SELECT COALESCE((SELECT mismatch_count FROM reconciliation_reports "
                                + "WHERE status = 'COMPLETED' ORDER BY id DESC LIMIT 1), 0)"))
                .register(meters);
    }

    private static double count(JdbcClient db, String sql) {
        return db.sql(sql).query(Long.class).single();
    }
}
