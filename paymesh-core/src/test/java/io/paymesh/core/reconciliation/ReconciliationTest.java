package io.paymesh.core.reconciliation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.paymesh.core.FakeBanks;
import io.paymesh.core.IntegrationTest;
import io.paymesh.core.payment.PaymentExecutor;
import io.paymesh.core.routing.ProviderRouting;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.transaction.annotation.Transactional;

/**
 * Each test damages data on purpose, so each runs in a transaction that is rolled back: the
 * ledger is append-only and the damage could not otherwise be removed.
 */
@Transactional
class ReconciliationTest extends IntegrationTest {

    @Autowired ReconciliationService reconciliation;
    @Autowired PaymentExecutor executor;
    @Autowired ProviderRouting routing;
    @Autowired FakeBanks banks;

    private Wallet customer;
    private Wallet merchant;

    @BeforeEach
    void freshBanksAndWallets() throws Exception {
        banks.clear();
        routing.reset();
        customer = wallet("CUSTOMER");
        merchant = wallet("MERCHANT");
        fund(adminToken(), customer.accountId(), 10_000, "fund-" + UUID.randomUUID()).andExpect(status().isCreated());
    }

    @Test
    void aCleanPaymentHasNoFindingsAndIsAnnouncedOnce() throws Exception {
        String id = settledPayment();

        assertEquals(Set.of(), findings(id));
        assertEquals(Set.of(), findings(id));

        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE event_type = 'PaymentReconciled' AND aggregate_id = ?",
                Integer.class, id));
    }

    @Test
    void findsDisagreementsWithTheBank() throws Exception {
        String wrongAmount = settledPayment();
        String forgotten = settledPayment();
        String takenButFailed = settledPayment();
        banks.changeSettledAmount(wrongAmount + "-1", 299);
        banks.forget(forgotten + "-1");
        jdbc.update("UPDATE payment_transactions SET status = 'FAILED' WHERE public_id = ?", takenButFailed);

        assertEquals(Set.of("AMOUNT_MISMATCH"), findings(wrongAmount));
        assertEquals(Set.of("MISSING_SETTLEMENT"), findings(forgotten));
        assertEquals(Set.of("STATUS_MISMATCH", "UNEXPECTED_LEDGER_ENTRY"), findings(takenButFailed));
    }

    @Test
    void findsASuccessWithNoLedgerEntry() throws Exception {
        String id = pay();
        jdbc.update("UPDATE payment_transactions SET status = 'SUCCESS', hold_active = FALSE WHERE public_id = ?", id);

        assertEquals(Set.of("MISSING_LEDGER_ENTRY", "STATUS_MISMATCH"), findings(id));
        assertEquals(Set.of("ORPHAN_HOLD"), findings(customer.accountId()));
    }

    @Test
    void findsDamagedJournalsAndBalances() throws Exception {
        String id = settledPayment();
        Long journal = jdbc.queryForObject(
                "SELECT id FROM ledger_transactions WHERE reference_id = ? AND kind = 'CAPTURE'", Long.class, id);
        String journalId = jdbc.queryForObject(
                "SELECT public_id FROM ledger_transactions WHERE id = ?", String.class, journal);
        jdbc.update("INSERT INTO ledger_entries (ledger_transaction_id, line_no, account_id, side, amount_minor) "
                + "VALUES (?, 3, ?, 'CREDIT', 300)", journal, internalId(merchant.accountId()));

        assertEquals(Set.of("UNBALANCED_JOURNAL", "DUPLICATE_ENTRY"), findings(journalId));
        assertEquals(Set.of("BALANCE_DRIFT"), findings(merchant.accountId()));
    }

    @Test
    void reportsAreForStaffOnly() throws Exception {
        mvc.perform(post("/api/v1/reconciliation/run").header("Authorization", bearer(customer.token())))
                .andExpect(status().isForbidden());
        String json = mvc.perform(post("/api/v1/reconciliation/run").header("Authorization", bearer(adminToken())))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String reportId = mapper.readTree(json).get("reportId").asText();
        mvc.perform(get("/api/v1/reconciliation/reports/" + reportId).header("Authorization", bearer(adminToken())))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/reconciliation/reports").header("Authorization", bearer(adminToken())))
                .andExpect(status().isOk());
    }

    /** Finding types reported about one resource by a fresh run. */
    private Set<String> findings(String resourceId) {
        ReconciliationService.Report report = reconciliation.run();
        assertEquals("COMPLETED", report.status());
        return new HashSet<>(jdbc.queryForList(
                "SELECT finding_type FROM reconciliation_items WHERE report_id = ? AND resource_id = ?",
                String.class, report.id(), resourceId));
    }

    private String settledPayment() throws Exception {
        String id = pay();
        Thread.sleep(10);
        assertEquals(true, executor.runOne(id));
        assertEquals("SUCCESS", jdbc.queryForObject(
                "SELECT status FROM payment_transactions WHERE public_id = ?", String.class, id));
        return id;
    }

    private String pay() throws Exception {
        String json = mvc.perform(post("/api/v1/payments")
                        .header("Authorization", bearer(customer.token()))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("payerAccountId", customer.accountId(),
                                "payeeAccountId", merchant.accountId(), "amountMinor", 300, "currency", "INR"))))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(json).get("paymentId").asText();
    }
}
