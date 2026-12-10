package io.paymesh.core.reconciliation;

import io.paymesh.core.payment.PaymentSettlement;
import io.paymesh.core.platform.error.ApiException;
import io.paymesh.core.provider.ProviderGateway;
import io.paymesh.core.routing.ProviderRouting;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Imports what each bank says it settled, then compares payments, ledger and balances inside one
 * snapshot so that payments in progress cannot look inconsistent. It reports and never repairs.
 */
@Service
public class ReconciliationService {

    private static final String SKIPPED = "PROVIDER_SKIPPED";

    public record Report(
            long id, String reportId, String status, int checkedCount, int mismatchCount,
            Instant startedAt, Instant completedAt) {
    }

    public record Item(String findingType, String resourceType, String resourceId, String message) {
    }

    private final JdbcClient jdbc;
    private final Findings findings;
    private final ProviderGateway gateway;
    private final ProviderRouting routing;
    private final PaymentSettlement payments;
    private final TransactionTemplate snapshot;

    ReconciliationService(JdbcClient jdbc, Findings findings, ProviderGateway gateway, ProviderRouting routing,
            PaymentSettlement payments, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.findings = findings;
        this.gateway = gateway;
        this.routing = routing;
        this.payments = payments;
        this.snapshot = new TransactionTemplate(transactionManager);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    public Report run() {
        String reportId = UUID.randomUUID().toString();
        jdbc.sql("INSERT INTO reconciliation_reports (public_id, status) VALUES (?, 'RUNNING')")
                .param(reportId)
                .update();
        try {
            Timestamp askedAt = jdbc.sql("SELECT CURRENT_TIMESTAMP(6)").query(Timestamp.class).single();
            Set<String> answered = new HashSet<>();
            List<String> silent = new ArrayList<>();
            for (ProviderRouting.ProviderView provider : routing.providers()) {
                if (importSettlements(provider.code())) {
                    answered.add(provider.code());
                } else {
                    silent.add(provider.code());
                }
            }
            snapshot.executeWithoutResult(status -> compare(reportId, answered, silent, askedAt));
        } catch (RuntimeException e) {
            jdbc.sql("UPDATE reconciliation_reports SET status = 'FAILED', completed_at = CURRENT_TIMESTAMP(6) "
                            + "WHERE public_id = ?")
                    .param(reportId)
                    .update();
            throw e;
        }
        return require(reportId);
    }

    public Report require(String reportId) {
        return jdbc.sql("SELECT * FROM reconciliation_reports WHERE public_id = ?")
                .param(reportId)
                .query((rs, row) -> map(rs))
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "REPORT_NOT_FOUND", "No such report"));
    }

    /** Newest first. */
    public List<Report> list(long before, int limit) {
        return jdbc.sql("SELECT * FROM reconciliation_reports WHERE id < ? ORDER BY id DESC LIMIT ?")
                .params(before, limit)
                .query((rs, row) -> map(rs))
                .list();
    }

    public List<Item> items(long reportRowId) {
        return jdbc.sql("SELECT finding_type, resource_type, resource_id, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(detail, '$.message')) AS message "
                        + "FROM reconciliation_items WHERE report_id = ? ORDER BY id LIMIT 1000")
                .param(reportRowId)
                .query((rs, row) -> new Item(rs.getString("finding_type"), rs.getString("resource_type"),
                        rs.getString("resource_id"), rs.getString("message")))
                .list();
    }

    /** False if the bank did not answer. */
    private boolean importSettlements(String provider) {
        Optional<List<ProviderGateway.Settlement>> records = gateway.settlements(provider);
        records.ifPresent(list -> list.forEach(s -> jdbc.sql(
                        "INSERT INTO provider_settlement_records "
                        + "(provider_id, provider_reference, amount_minor, currency, status, settled_at) "
                        + "SELECT id, ?, ?, ?, 'SUCCEEDED', ? FROM payment_providers WHERE code = ? "
                        + "ON DUPLICATE KEY UPDATE amount_minor = ?")
                .params(s.reference(), s.amountMinor(), s.currency(), Timestamp.from(s.settledAt()), provider,
                        s.amountMinor())
                .update()));
        return records.isPresent();
    }

    private void compare(String reportId, Set<String> answered, List<String> silent, Timestamp askedAt) {
        long row = require(reportId).id();
        int checked = jdbc.sql("SELECT COUNT(*) FROM payment_transactions").query(Integer.class).single();
        List<Findings.Finding> found = new ArrayList<>(findings.internal());
        found.addAll(findings.againstBanks(answered, askedAt));

        found.forEach(f -> save(row, f));
        silent.forEach(provider -> save(row, new Findings.Finding(SKIPPED, "PROVIDER", provider,
                "the bank did not answer, so missing records were not checked")));

        Set<String> flagged = found.stream().map(Findings.Finding::resourceId).collect(Collectors.toSet());
        findings.matchedButNotAnnounced().stream()
                .filter(id -> !flagged.contains(id))
                .forEach(payments::markReconciled);

        jdbc.sql("UPDATE reconciliation_reports SET status = 'COMPLETED', checked_count = ?, mismatch_count = ?, "
                        + "completed_at = CURRENT_TIMESTAMP(6) WHERE id = ?")
                .params(checked, found.size(), row)
                .update();
    }

    private void save(long reportRowId, Findings.Finding finding) {
        jdbc.sql("INSERT INTO reconciliation_items (report_id, finding_type, resource_type, resource_id, detail) "
                        + "VALUES (?, ?, ?, ?, JSON_OBJECT('message', ?))")
                .params(reportRowId, finding.type(), finding.resourceType(), finding.resourceId(), finding.message())
                .update();
    }

    private static Report map(java.sql.ResultSet rs) throws java.sql.SQLException {
        Timestamp completed = rs.getTimestamp("completed_at");
        return new Report(rs.getLong("id"), rs.getString("public_id"), rs.getString("status"),
                rs.getInt("checked_count"), rs.getInt("mismatch_count"),
                rs.getTimestamp("started_at").toInstant(), completed == null ? null : completed.toInstant());
    }
}
