package io.paymesh.domain.ledger;

import static io.paymesh.domain.ledger.EntrySide.CREDIT;
import static io.paymesh.domain.ledger.EntrySide.DEBIT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.paymesh.domain.money.Money;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class LedgerTest {

    private static final long CASH = 1;
    private static final long CUSTOMER = 2;
    private static final long MERCHANT = 3;

    private static Money inr(long amount) {
        return Money.of(amount, "INR");
    }

    @Test
    void unbalancedOrMalformedJournalsCannotExist() {
        assertThrows(UnbalancedJournalException.class, () -> new Journal(Journal.Kind.CAPTURE, "p", List.of(
                new Posting(CUSTOMER, DEBIT, inr(100)), new Posting(MERCHANT, CREDIT, inr(99)))));
        assertThrows(UnbalancedJournalException.class, () -> new Journal(Journal.Kind.CAPTURE, "p", List.of(
                new Posting(CUSTOMER, DEBIT, inr(100)), new Posting(MERCHANT, CREDIT, Money.of(100, "USD")))));
        assertThrows(UnbalancedJournalException.class, () -> new Journal(Journal.Kind.CAPTURE, "p", List.of(
                new Posting(CUSTOMER, DEBIT, inr(100)))));
        assertThrows(IllegalArgumentException.class, () -> new Posting(CUSTOMER, DEBIT, inr(0)));
        assertThrows(IllegalArgumentException.class, () -> new Posting(CUSTOMER, DEBIT, inr(-5)));
        assertThrows(IllegalArgumentException.class, () -> Journal.capture("p", CUSTOMER, CUSTOMER, inr(1)));
    }

    @Test
    void refundMirrorsCapture() {
        Journal capture = Journal.capture("p", CUSTOMER, MERCHANT, inr(300));
        Journal refund = Journal.refund("p", CUSTOMER, MERCHANT, inr(300));
        assertEquals(CUSTOMER, capture.postings().get(0).accountId());
        assertEquals(MERCHANT, refund.postings().get(0).accountId());
        assertEquals(CUSTOMER, refund.postings().get(1).accountId());
    }

    @Test
    void failedPaymentLeavesPostedBalanceUntouched() {
        BalanceState wallet = new BalanceState(CREDIT, false, 1000, 0);
        BalanceState after = wallet.hold(300).release(300);
        assertEquals(wallet, after);
    }

    @Test
    void holdsCannotOverspend() {
        BalanceState wallet = new BalanceState(CREDIT, false, 1000, 0).hold(700);
        assertEquals(300, wallet.available());
        assertThrows(InsufficientFundsException.class, () -> wallet.hold(301));
        assertThrows(InsufficientFundsException.class, () -> wallet.apply(DEBIT, 301));
    }

    @Test
    void captureReleasesTheHoldThenDebits() {
        BalanceState held = new BalanceState(CREDIT, false, 300, 0).hold(300);
        assertThrows(InsufficientFundsException.class, () -> held.apply(DEBIT, 300));
        assertEquals(new BalanceState(CREDIT, false, 0, 0), held.release(300).apply(DEBIT, 300));
    }

    @Test
    void cannotReleaseMoreThanHeld() {
        BalanceState wallet = new BalanceState(CREDIT, false, 100, 10);
        assertThrows(IllegalStateException.class, () -> wallet.release(11));
    }

    /** Random funding, payments and refunds: assets must always equal liabilities. */
    @Test
    void booksStayBalancedUnderRandomActivity() {
        Random random = new Random(42);
        BalanceState[] accounts = {null,
            new BalanceState(DEBIT, false, 0, 0),
            new BalanceState(CREDIT, false, 0, 0),
            new BalanceState(CREDIT, false, 0, 0)};
        List<Journal> posted = new ArrayList<>();
        int refused = 0;

        for (int i = 0; i < 10_000; i++) {
            Money amount = inr(1 + random.nextInt(500));
            Journal journal = switch (random.nextInt(3)) {
                case 0 -> Journal.funding("f" + i, CASH, CUSTOMER, amount);
                case 1 -> Journal.capture("p" + i, CUSTOMER, MERCHANT, amount);
                default -> Journal.refund("p" + i, CUSTOMER, MERCHANT, amount);
            };
            try {
                BalanceState[] next = accounts.clone();
                for (Posting p : journal.postings()) {
                    int id = (int) p.accountId();
                    next[id] = next[id].apply(p.side(), p.amount().minorUnits());
                }
                accounts = next;
                posted.add(journal);
            } catch (InsufficientFundsException e) {
                refused++;
            }
            assertEquals(accounts[1].posted(), accounts[2].posted() + accounts[3].posted());
        }

        long debits = total(posted, DEBIT);
        assertEquals(debits, total(posted, CREDIT));
        assertEquals(true, refused > 0, "the run should have exercised the overdraft path");
    }

    private static long total(List<Journal> journals, EntrySide side) {
        return journals.stream().flatMap(j -> j.postings().stream())
                .filter(p -> p.side() == side)
                .mapToLong(p -> p.amount().minorUnits()).sum();
    }

    @Test
    void moneyRejectsOverflowAndMixedCurrencies() {
        assertThrows(ArithmeticException.class, () -> inr(Long.MAX_VALUE).plus(inr(1)));
        assertThrows(IllegalArgumentException.class, () -> inr(1).plus(Money.of(1, "USD")));
        assertThrows(IllegalArgumentException.class, () -> Money.of(1, "rupees"));
        assertEquals(inr(70), inr(100).minus(inr(30)));
    }
}
