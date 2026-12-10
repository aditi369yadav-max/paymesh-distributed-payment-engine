package io.paymesh.simulator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

class BankTest {

    private final Bank bank = new Bank(
            new Bank.Behaviour(1.0, 0, 0, 0, true, 100, 1_000, 5_000), new Random(1));

    @Test
    void aReferenceIsProcessedOnce() {
        assertEquals(Bank.State.SUCCEEDED, bank.charge("a", 500).state());
        bank.configure(new Bank.Behaviour(0.0, 0, 0, 0, true, 100, 1_000, 5_000));
        assertEquals(Bank.State.SUCCEEDED, bank.charge("a", 500).state());
        assertEquals(Bank.State.DECLINED, bank.charge("b", 500).state());
    }

    @Test
    void aVoidedReferenceIsNeverCharged() {
        assertEquals(Bank.State.VOIDED, bank.voidReference("late"));
        assertEquals(Bank.State.VOIDED, bank.charge("late", 500).state());
        bank.charge("done", 500);
        assertEquals(Bank.State.SUCCEEDED, bank.voidReference("done"));
    }

    @Test
    void downOrOutOfLimitsRejectsWithoutRecording() {
        assertEquals(Bank.State.REJECTED, bank.charge("big", 5_000).state());
        bank.fail(Bank.Failure.DOWN);
        assertEquals(Bank.State.REJECTED, bank.charge("a", 500).state());
        assertEquals(Bank.State.NOT_FOUND, bank.status("a"));
        bank.recover();
        assertEquals(Bank.State.SUCCEEDED, bank.charge("a", 500).state());
    }

    @Test
    void settlementsListOnlyMoneyTakenAndCanBeFalsified() {
        bank.charge("a", 500);
        bank.voidReference("b");
        assertEquals(1, bank.settlements().size());
        assertTrue(bank.tamper("a", 499));
        assertEquals(499, bank.settlements().get(0).amountMinor());
    }

    @Test
    void timeoutMovesMoneyButErrorDoesNot() {
        bank.fail(Bank.Failure.TIMEOUT);
        assertEquals(5_000, bank.charge("slow", 500).delayMs());
        assertEquals(Bank.State.SUCCEEDED, bank.status("slow"));

        bank.fail(Bank.Failure.ERROR);
        assertTrue(bank.charge("broken", 500).error());
        assertEquals(Bank.State.NOT_FOUND, bank.status("broken"));
    }
}
