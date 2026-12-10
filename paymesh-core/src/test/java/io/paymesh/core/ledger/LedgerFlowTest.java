package io.paymesh.core.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.paymesh.core.IntegrationTest;
import io.paymesh.core.simulation.FundingService;
import io.paymesh.domain.ledger.InsufficientFundsException;
import io.paymesh.domain.ledger.Journal;
import io.paymesh.domain.money.Money;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

class LedgerFlowTest extends IntegrationTest {

    private static final AtomicInteger SEQUENCE = new AtomicInteger();
    private static String cachedAdminToken;

    @Autowired LedgerService ledger;
    @Autowired FundingService funding;

    private record Wallet(String token, String accountId) {
    }

    @Test
    void aNewWalletIsEmptyAndThereIsOnlyOne() throws Exception {
        Wallet wallet = wallet("CUSTOMER");
        balance(wallet).andExpect(jsonPath("$.postedMinor").value(0))
                .andExpect(jsonPath("$.availableMinor").value(0));
        openAccount(wallet.token())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ACCOUNT_EXISTS"));
    }

    @Test
    void fundingCreditsTheWalletWithABalancedJournal() throws Exception {
        Wallet wallet = wallet("CUSTOMER");
        String json = fund(adminToken(), wallet.accountId(), 5_000, "fund-" + UUID.randomUUID())
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String transactionId = mapper.readTree(json).get("transactionId").asText();

        balance(wallet).andExpect(jsonPath("$.postedMinor").value(5_000));
        mvc.perform(get("/api/v1/ledger/accounts/" + wallet.accountId()).header("Authorization", bearer(wallet.token())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].side").value("CREDIT"));
        mvc.perform(get("/api/v1/ledger/transactions/" + transactionId).header("Authorization", bearer(adminToken())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entries.length()").value(2));
        assertBooksAreConsistent();
    }

    @Test
    void aRepeatedFundingReferenceCreditsOnce() throws Exception {
        Wallet wallet = wallet("CUSTOMER");
        String reference = "fund-" + UUID.randomUUID();
        long admin = jdbc.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, ADMIN_EMAIL);

        List<FundingService.Result> results =
                inParallel(10, () -> funding.fund(wallet.accountId(), 700, reference, admin));

        assertEquals(1, results.stream().filter(r -> !r.replayed()).count());
        assertEquals(1, results.stream().map(FundingService.Result::transactionId).distinct().count());
        balance(wallet).andExpect(jsonPath("$.postedMinor").value(700));
        fund(adminToken(), wallet.accountId(), 701, reference)
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("REFERENCE_REUSED"));
    }

    @Test
    void concurrentTransfersCannotOverspend() throws Exception {
        Wallet payer = wallet("CUSTOMER");
        Wallet payee = wallet("MERCHANT");
        fund(adminToken(), payer.accountId(), 1_000, "fund-" + UUID.randomUUID()).andExpect(status().isCreated());
        long from = internalId(payer.accountId());
        long to = internalId(payee.accountId());

        List<Boolean> outcomes = inParallel(50, () -> {
            try {
                ledger.post(Journal.capture(UUID.randomUUID().toString(), from, to, Money.of(100, "INR")), "PAYMENT");
                return true;
            } catch (InsufficientFundsException e) {
                return false;
            }
        });

        assertEquals(10, outcomes.stream().filter(ok -> ok).count());
        balance(payer).andExpect(jsonPath("$.postedMinor").value(0));
        balance(payee).andExpect(jsonPath("$.postedMinor").value(1_000));
        assertEquals(10, jdbc.queryForObject(
                "SELECT COUNT(*) FROM ledger_entries WHERE account_id = ? AND side = 'DEBIT'", Integer.class, from));
        assertBooksAreConsistent();
    }

    @Test
    void strangersSeeNothingAndOnlyAdminsCreateMoney() throws Exception {
        Wallet mine = wallet("CUSTOMER");
        Wallet stranger = wallet("CUSTOMER");

        mvc.perform(get("/api/v1/accounts/" + mine.accountId() + "/balance")
                        .header("Authorization", bearer(stranger.token())))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/ledger/accounts/" + mine.accountId())
                        .header("Authorization", bearer(stranger.token())))
                .andExpect(status().isNotFound());
        fund(mine.token(), mine.accountId(), 100, "self-" + UUID.randomUUID()).andExpect(status().isForbidden());
    }

    private void assertBooksAreConsistent() {
        assertEquals(0, jdbc.queryForList("""
                SELECT ledger_transaction_id FROM ledger_entries
                GROUP BY ledger_transaction_id
                HAVING SUM(CASE side WHEN 'DEBIT' THEN amount_minor ELSE -amount_minor END) <> 0
                """).size(), "unbalanced journals");
        assertEquals(0, jdbc.queryForList("""
                SELECT a.id FROM accounts a
                JOIN account_balances b ON b.account_id = a.id
                LEFT JOIN ledger_entries e ON e.account_id = a.id
                GROUP BY a.id, a.normal_side, b.posted_minor
                HAVING b.posted_minor <> COALESCE(SUM(
                    CASE WHEN e.side = a.normal_side THEN e.amount_minor ELSE -e.amount_minor END), 0)
                """).size(), "balances that disagree with the ledger");
    }

    private <T> List<T> inParallel(int count, Callable<T> task) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        List<T> results = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(count)) {
            for (int i = 0; i < count; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
        }
        return results;
    }

    private Wallet wallet(String type) throws Exception {
        int n = SEQUENCE.incrementAndGet();
        String email = "ledger-" + n + "@example.test";
        String ip = "10.1.0." + n;
        register(email, PASSWORD, type, ip).andExpect(status().isCreated());
        String token = token(email, PASSWORD, ip);
        String json = openAccount(token).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return new Wallet(token, mapper.readTree(json).get("accountId").asText());
    }

    private ResultActions openAccount(String token) throws Exception {
        return mvc.perform(post("/api/v1/accounts")
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currency\":\"INR\"}"));
    }

    private ResultActions balance(Wallet wallet) throws Exception {
        return mvc.perform(get("/api/v1/accounts/" + wallet.accountId() + "/balance")
                .header("Authorization", bearer(wallet.token())))
                .andExpect(status().isOk());
    }

    private ResultActions fund(String token, String accountId, long amount, String reference) throws Exception {
        return mvc.perform(post("/api/v1/simulation/accounts/" + accountId + "/fund")
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amountMinor\":" + amount + ",\"reference\":\"" + reference + "\"}"));
    }

    private String adminToken() throws Exception {
        if (cachedAdminToken == null) {
            cachedAdminToken = token(ADMIN_EMAIL, ADMIN_PASSWORD, "10.1.1.1");
        }
        return cachedAdminToken;
    }

    private long internalId(String accountId) {
        return jdbc.queryForObject("SELECT id FROM accounts WHERE public_id = ?", Long.class, accountId);
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }
}
