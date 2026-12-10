package io.paymesh.domain.ledger;

import io.paymesh.domain.money.Money;
import java.util.Objects;

/** One line of a journal. The amount is always positive; direction is the side. */
public record Posting(long accountId, EntrySide side, Money amount) {

    public Posting {
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(amount, "amount");
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("posting amount must be positive: " + amount.minorUnits());
        }
    }
}
