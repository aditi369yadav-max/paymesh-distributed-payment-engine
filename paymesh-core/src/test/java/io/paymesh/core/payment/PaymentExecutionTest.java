package io.paymesh.core.payment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.paymesh.core.FakeBanks;
import io.paymesh.core.IntegrationTest;
import io.paymesh.core.routing.ProviderRouting;
import io.paymesh.domain.payment.AttemptOutcome;
import io.paymesh.domain.payment.ProviderState;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

class PaymentExecutionTest extends IntegrationTest {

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
    void aSuccessfulChargeMovesTheMoney() throws Exception {
        String id = pay();
        step(id);

        assertState(id, "SUCCESS", null);
        assertEquals(List.of("SUCCESS"), outcomes(id));
        balances(9_700, 0, 300);
    }

    @Test
    void slowBankCallsDoNotQueueBehindEachOther() throws Exception {
        List<String> ids = List.of(pay(), pay(), pay(), pay());
        banks.willWaitForEachOther(ids);   // one at a time, none of these could ever finish

        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(20).toNanos();
        while (!ids.stream().allMatch(this::succeeded) && System.nanoTime() < deadline) {
            executor.dispatchDue();
            Thread.sleep(50);
        }

        for (String id : ids) {
            assertState(id, "SUCCESS", null);
        }
        balances(8_800, 0, 1_200);
    }

    private boolean succeeded(String id) {
        return "SUCCESS".equals(jdbc.queryForObject(
                "SELECT status FROM payment_transactions WHERE public_id = ?", String.class, id));
    }

    @Test
    void aRejectionFailsOverToAnotherBank() throws Exception {
        banks.willAnswer(AttemptOutcome.REJECTED, null);
        String id = pay();
        step(id);
        assertState(id, "PENDING", null);
        step(id);

        assertState(id, "SUCCESS", null);
        assertEquals(List.of("REJECTED", "SUCCESS"), outcomes(id));
        assertNotEquals(banks.providersCalled.get(0), banks.providersCalled.get(1));
        balances(9_700, 0, 300);
    }

    @Test
    void aDeclineIsNotShoppedAround() throws Exception {
        banks.willAnswer(AttemptOutcome.DECLINED, ProviderState.DECLINED);
        String id = pay();
        step(id);

        assertState(id, "FAILED", "DECLINED");
        assertEquals(1, banks.charged.size());
        balances(10_000, 0, 0);
    }

    @Test
    void aTimeoutThatSucceededIsFoundNotRepeated() throws Exception {
        banks.willAnswer(AttemptOutcome.UNKNOWN, ProviderState.SUCCEEDED);
        String id = pay();
        step(id);
        assertState(id, "UNKNOWN", null);
        balances(10_000, 300, 0);
        step(id);

        assertState(id, "SUCCESS", null);
        assertEquals(1, banks.charged.size());
        balances(9_700, 0, 300);
    }

    @Test
    void anUnseenChargeIsVoidedBeforeFailingOver() throws Exception {
        banks.willAnswer(AttemptOutcome.UNKNOWN, null);
        String id = pay();
        step(id);
        step(id);
        assertEquals(List.of("VOIDED"), outcomes(id));
        step(id);

        assertState(id, "SUCCESS", null);
        assertEquals(List.of("VOIDED", "SUCCESS"), outcomes(id));
        balances(9_700, 0, 300);
    }

    @Test
    void withNoAnswerTheMoneyStaysHeldAndNothingIsResent() throws Exception {
        banks.willAnswer(AttemptOutcome.UNKNOWN, ProviderState.SUCCEEDED);
        banks.statusUnreachable = true;
        String id = pay();
        step(id);
        step(id);
        step(id);

        assertState(id, "UNKNOWN", null);
        assertEquals(1, banks.charged.size());
        balances(10_000, 300, 0);
    }

    @Test
    void afterEveryBankRefusesThePaymentFails() throws Exception {
        for (int i = 0; i < 3; i++) {
            banks.willAnswer(AttemptOutcome.NOT_SENT, null);
        }
        String id = pay();
        step(id);
        step(id);
        step(id);

        assertState(id, "FAILED", "PROVIDERS_EXHAUSTED");
        assertEquals(3, banks.providersCalled.stream().distinct().count());
        balances(10_000, 0, 0);
    }

    @Test
    void aWorkerThatDiesMidChargeIsRecoveredWithoutASecondCharge() throws Exception {
        banks.willCrashAfterSucceeding();
        String id = pay();
        step(id);
        assertState(id, "PROCESSING", null);
        assertEquals(false, executor.runOne(id), "still leased");

        jdbc.update("UPDATE payment_transactions SET lease_until = CURRENT_TIMESTAMP(6) - INTERVAL 1 SECOND "
                + "WHERE public_id = ?", id);
        step(id);
        assertState(id, "UNKNOWN", null);
        step(id);

        assertState(id, "SUCCESS", null);
        assertEquals(1, banks.charged.size());
        balances(9_700, 0, 300);
    }

    @Test
    void severalWorkersChargeEachPaymentOnce() throws Exception {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            ids.add(pay());
        }

        inParallel(4, executor::runDue);
        for (int i = 0; i < 5; i++) {
            executor.runDue();
        }

        for (String id : ids) {
            assertState(id, "SUCCESS", null);
            assertEquals(1, banks.charged.stream().filter(r -> r.startsWith(id)).count());
        }
        balances(10_000 - 12 * 300, 0, 12 * 300);
    }

    @Test
    void unhealthyBanksAreNotCalled() throws Exception {
        banks.allUnhealthy = true;
        routing.refreshHealth();
        String id = pay();
        step(id);

        assertState(id, "PENDING", null);
        assertEquals(0, banks.charged.size());
        balances(10_000, 300, 0);
    }

    @Test
    void routingIsVisibleToStaffAndChangedOnlyByAdmins() throws Exception {
        mvc.perform(get("/api/v1/routing/providers").header("Authorization", bearer(customer.token())))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/routing/strategy").header("Authorization", bearer(adminToken()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"strategy\":\"ROUND_ROBIN\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/routing/providers").header("Authorization", bearer(adminToken())))
                .andExpect(jsonPath("$.strategy").value("ROUND_ROBIN"))
                .andExpect(jsonPath("$.providers.length()").value(3));
        mvc.perform(post("/api/v1/simulation/providers/NOPE/failure").header("Authorization", bearer(adminToken())))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/simulation/reset").header("Authorization", bearer(adminToken())))
                .andExpect(status().isOk());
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

    /** One executor step, after any retry delay has passed. */
    private void step(String id) throws InterruptedException {
        Thread.sleep(30);
        assertEquals(true, executor.runOne(id), "payment was not due");
    }

    private void assertState(String id, String expected, String failureCode) {
        var row = jdbc.queryForMap("SELECT status, failure_code FROM payment_transactions WHERE public_id = ?", id);
        assertEquals(expected, row.get("status"));
        assertEquals(failureCode, row.get("failure_code"));
    }

    private List<String> outcomes(String id) {
        return jdbc.queryForList("SELECT a.outcome FROM payment_attempts a "
                + "JOIN payment_transactions p ON p.id = a.payment_id WHERE p.public_id = ? ORDER BY a.attempt_no",
                String.class, id);
    }

    private void balances(long customerPosted, long customerHeld, long merchantPosted) throws Exception {
        balance(customer).andExpect(jsonPath("$.postedMinor").value(customerPosted))
                .andExpect(jsonPath("$.heldMinor").value(customerHeld));
        balance(merchant).andExpect(jsonPath("$.postedMinor").value(merchantPosted));
        assertBooksAreConsistent();
    }
}
