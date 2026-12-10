package io.paymesh.core.payment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import io.paymesh.core.IntegrationTest;
import io.paymesh.domain.payment.IllegalStateTransitionException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

class PaymentFlowTest extends IntegrationTest {

    @Autowired PaymentSettlement settlement;

    private record Reply(int status, JsonNode body) {
        String paymentId() {
            return body.path("paymentId").asText();
        }
    }

    private record Parties(Wallet customer, Wallet merchant) {
    }

    @Test
    void anAcceptedPaymentHoldsTheMoneyWithoutMovingIt() throws Exception {
        Parties p = parties(1_000);
        Reply reply = pay(p, 300, key());

        assertEquals(202, reply.status());
        assertEquals("PENDING", reply.body().get("status").asText());
        balance(p.customer()).andExpect(jsonPath("$.postedMinor").value(1_000))
                .andExpect(jsonPath("$.heldMinor").value(300))
                .andExpect(jsonPath("$.availableMinor").value(700));
        assertEquals(0, ledgerTransactions(reply.paymentId()));
    }

    @Test
    void simultaneousDuplicatesDebitOnce() throws Exception {
        Parties p = parties(1_000);
        String key = key();

        List<Reply> replies = inParallel(10, () -> pay(p, 300, key));

        assertEquals(1, replies.stream().filter(r -> r.status() == 202).count());
        assertEquals(9, replies.stream().filter(r -> r.status() == 200).count());
        assertEquals(1, replies.stream().map(Reply::paymentId).distinct().count());
        balance(p.customer()).andExpect(jsonPath("$.heldMinor").value(300));

        Reply changed = pay(p, 301, key);
        assertEquals(422, changed.status());
        assertEquals("IDEMPOTENCY_KEY_REUSED", changed.body().get("code").asText());
    }

    @Test
    void simultaneousPaymentsCannotOverspend() throws Exception {
        Parties p = parties(500);

        List<Reply> replies = inParallel(20, () -> pay(p, 100, key()));

        assertEquals(5, replies.stream().filter(r -> r.body().get("status").asText().equals("PENDING")).count());
        assertEquals(15, replies.stream().filter(r -> r.body().get("status").asText().equals("FAILED")).count());
        balance(p.customer()).andExpect(jsonPath("$.availableMinor").value(0));
    }

    @Test
    void captureMovesMoneyAndFailureLeavesTheLedgerAlone() throws Exception {
        Parties p = parties(1_000);
        String captured = pay(p, 300, key()).paymentId();
        String failed = pay(p, 200, key()).paymentId();

        settlement.startProcessing(captured);
        settlement.capture(captured);
        settlement.startProcessing(failed);
        settlement.fail(failed, "DECLINED");

        balance(p.customer()).andExpect(jsonPath("$.postedMinor").value(700))
                .andExpect(jsonPath("$.heldMinor").value(0));
        balance(p.merchant()).andExpect(jsonPath("$.postedMinor").value(300));
        assertEquals(1, ledgerTransactions(captured));
        assertEquals(0, ledgerTransactions(failed));
        assertBooksAreConsistent();
    }

    @Test
    void invalidTransitionsChangeNothing() throws Exception {
        Parties p = parties(1_000);
        String id = pay(p, 300, key()).paymentId();

        assertThrows(IllegalStateTransitionException.class, () -> settlement.capture(id));
        settlement.startProcessing(id);
        settlement.capture(id);
        assertThrows(IllegalStateTransitionException.class, () -> settlement.capture(id));
        assertThrows(IllegalStateTransitionException.class, () -> settlement.fail(id, "LATE"));

        balance(p.merchant()).andExpect(jsonPath("$.postedMinor").value(300));
        assertEquals(1, ledgerTransactions(id));
    }

    @Test
    void aRefundHappensExactlyOnce() throws Exception {
        Parties p = parties(1_000);
        String id = pay(p, 300, key()).paymentId();
        refund(p.merchant(), id, key()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        settlement.startProcessing(id);
        settlement.capture(id);

        List<Integer> statuses = inParallel(8,
                () -> refund(p.merchant(), id, key()).andReturn().getResponse().getStatus());

        assertEquals(1, statuses.stream().filter(s -> s == 200).count());
        assertEquals(7, statuses.stream().filter(s -> s == 409).count());
        balance(p.customer()).andExpect(jsonPath("$.postedMinor").value(1_000));
        balance(p.merchant()).andExpect(jsonPath("$.postedMinor").value(0));
        assertEquals(2, ledgerTransactions(id));
        assertBooksAreConsistent();
    }

    @Test
    void paymentsArePrivateAndPaged() throws Exception {
        Parties p = parties(1_000);
        String first = pay(p, 100, key()).paymentId();
        String second = pay(p, 100, key()).paymentId();
        Wallet stranger = wallet("CUSTOMER");

        mvc.perform(get("/api/v1/payments/" + first).header("Authorization", bearer(stranger.token())))
                .andExpect(status().isNotFound());
        refund(p.customer(), first, key()).andExpect(status().isForbidden());

        String page = mvc.perform(get("/api/v1/payments?limit=1").header("Authorization", bearer(p.customer().token())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].paymentId").value(second))
                .andReturn().getResponse().getContentAsString();
        long cursor = mapper.readTree(page).get("nextCursor").asLong();
        mvc.perform(get("/api/v1/payments?limit=1&cursor=" + cursor)
                        .header("Authorization", bearer(p.customer().token())))
                .andExpect(jsonPath("$.items[0].paymentId").value(first))
                .andExpect(jsonPath("$.nextCursor").isEmpty());
    }

    private Parties parties(long funds) throws Exception {
        Wallet customer = wallet("CUSTOMER");
        Wallet merchant = wallet("MERCHANT");
        fund(adminToken(), customer.accountId(), funds, "fund-" + UUID.randomUUID()).andExpect(status().isCreated());
        return new Parties(customer, merchant);
    }

    private Reply pay(Parties p, long amount, String key) throws Exception {
        String body = "{\"payerAccountId\":\"" + p.customer().accountId()
                + "\",\"payeeAccountId\":\"" + p.merchant().accountId()
                + "\",\"amountMinor\":" + amount + ",\"currency\":\"INR\"}";
        var response = mvc.perform(post("/api/v1/payments")
                        .header("Authorization", bearer(p.customer().token()))
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn().getResponse();
        return new Reply(response.getStatus(), mapper.readTree(response.getContentAsString()));
    }

    private ResultActions refund(Wallet who, String paymentId, String key) throws Exception {
        return mvc.perform(post("/api/v1/payments/" + paymentId + "/refund")
                .header("Authorization", bearer(who.token()))
                .header("Idempotency-Key", key));
    }

    private int ledgerTransactions(String paymentId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM ledger_transactions WHERE reference_type = 'PAYMENT' AND reference_id = ?",
                Integer.class, paymentId);
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }
}
