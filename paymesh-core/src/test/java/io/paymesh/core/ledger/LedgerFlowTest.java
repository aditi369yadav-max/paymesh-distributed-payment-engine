package io.paymesh.core.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.paymesh.core.IntegrationTest;
import io.paymesh.core.simulation.FundingService;
import io.paymesh.domain.ledger.InsufficientFundsException;
import io.paymesh.domain.ledger.Journal;
import io.paymesh.domain.money.Money;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

class LedgerFlowTest extends IntegrationTest {

    @Autowired LedgerService ledger;
    @Autowired FundingService funding;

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
}
