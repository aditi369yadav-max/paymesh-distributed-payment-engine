package io.paymesh.core.platform.error;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.CannotCreateTransactionException;

class DatabaseDownTest {

    @Test
    void anUnreachableDatabaseIsATemporaryFailure() {
        var response = new GlobalExceptionHandler()
                .handleDatabaseDown(new CannotCreateTransactionException("no connection"));

        assertEquals(503, response.getStatusCode().value());
        assertEquals("DATABASE_UNAVAILABLE", response.getBody().getProperties().get("code"));
    }
}
