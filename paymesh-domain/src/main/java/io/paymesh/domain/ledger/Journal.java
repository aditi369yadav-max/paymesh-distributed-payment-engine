package io.paymesh.domain.ledger;

import io.paymesh.domain.money.Money;
import java.util.List;
import java.util.Objects;

/** An immutable, balanced double-entry transaction. An unbalanced one cannot be constructed. */
public record Journal(Kind kind, String referenceId, List<Posting> postings) {

    public enum Kind { FUNDING, CAPTURE, REFUND, REVERSAL }

    public Journal {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(referenceId, "referenceId");
        postings = List.copyOf(postings);
        if (postings.size() < 2) {
            throw new UnbalancedJournalException("a journal needs at least two postings");
        }
        String currency = postings.getFirst().amount().currency();
        long net = 0;
        for (Posting p : postings) {
            if (!p.amount().currency().equals(currency)) {
                throw new UnbalancedJournalException("a journal must use one currency");
            }
            long signed = p.side() == EntrySide.DEBIT ? p.amount().minorUnits() : -p.amount().minorUnits();
            net = Math.addExact(net, signed);
        }
        if (net != 0) {
            throw new UnbalancedJournalException("debits and credits differ by " + net);
        }
    }

    public static Journal funding(String referenceId, long cashAccount, long wallet, Money amount) {
        return transfer(Kind.FUNDING, referenceId, cashAccount, wallet, amount);
    }

    public static Journal capture(String paymentId, long payer, long payee, Money amount) {
        return transfer(Kind.CAPTURE, paymentId, payer, payee, amount);
    }

    public static Journal refund(String paymentId, long payer, long payee, Money amount) {
        return transfer(Kind.REFUND, paymentId, payee, payer, amount);
    }

    public static Journal reversal(String paymentId, long payer, long payee, Money amount) {
        return transfer(Kind.REVERSAL, paymentId, payee, payer, amount);
    }

    private static Journal transfer(Kind kind, String ref, long debit, long credit, Money amount) {
        if (debit == credit) {
            throw new IllegalArgumentException("debit and credit accounts must differ");
        }
        return new Journal(kind, ref, List.of(
                new Posting(debit, EntrySide.DEBIT, amount),
                new Posting(credit, EntrySide.CREDIT, amount)));
    }
}
