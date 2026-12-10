package io.paymesh.domain.payment;

import static io.paymesh.domain.payment.PaymentStatus.CREATED;
import static io.paymesh.domain.payment.PaymentStatus.FAILED;
import static io.paymesh.domain.payment.PaymentStatus.PENDING;
import static io.paymesh.domain.payment.PaymentStatus.PROCESSING;
import static io.paymesh.domain.payment.PaymentStatus.REFUNDED;
import static io.paymesh.domain.payment.PaymentStatus.REVERSED;
import static io.paymesh.domain.payment.PaymentStatus.SUCCESS;
import static io.paymesh.domain.payment.PaymentStatus.UNKNOWN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PaymentStatusTest {

    /** Written out independently of the implementation, so a stray new edge fails the test. */
    private static final Set<String> ALLOWED = Set.of(
            "CREATED>PENDING", "CREATED>FAILED",
            "PENDING>PROCESSING", "PENDING>FAILED",
            "PROCESSING>SUCCESS", "PROCESSING>FAILED", "PROCESSING>PENDING", "PROCESSING>UNKNOWN",
            "UNKNOWN>SUCCESS", "UNKNOWN>FAILED", "UNKNOWN>PENDING",
            "SUCCESS>REFUNDED", "SUCCESS>REVERSED");

    @Test
    void onlyTheDocumentedTransitionsAreAccepted() {
        Set<String> accepted = new HashSet<>();
        for (PaymentStatus from : PaymentStatus.values()) {
            for (PaymentStatus to : PaymentStatus.values()) {
                if (from.canTransitionTo(to)) {
                    accepted.add(from + ">" + to);
                    assertEquals(to, from.transitionTo(to));
                } else {
                    assertThrows(IllegalStateTransitionException.class, () -> from.transitionTo(to));
                }
            }
        }
        assertEquals(ALLOWED, accepted);
    }

    @Test
    void terminalStates() {
        for (PaymentStatus s : Set.of(FAILED, REFUNDED, REVERSED)) {
            assertTrue(s.isTerminal(), s.name());
        }
        for (PaymentStatus s : Set.of(CREATED, PENDING, PROCESSING, UNKNOWN, SUCCESS)) {
            assertTrue(!s.isTerminal(), s.name());
        }
    }
}
