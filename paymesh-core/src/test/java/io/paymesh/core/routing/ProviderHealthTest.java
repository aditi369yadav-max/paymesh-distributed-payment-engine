package io.paymesh.core.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.paymesh.core.provider.ProviderGateway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;

class ProviderHealthTest {

    @Test
    void banksAreStillCheckedWhileTheDatabaseIsDown() {
        JdbcClient database = mock(JdbcClient.class);
        when(database.sql(anyString())).thenThrow(new DataAccessResourceFailureException("down"));
        ProviderGateway banks = mock(ProviderGateway.class);
        when(banks.healthy("ALPHA")).thenReturn(false);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        ProviderRouting routing = new ProviderRouting(database, banks, meters);
        routing.tryAcquire("ALPHA");   // a bank seen before the database went away

        routing.refreshHealth();

        assertEquals(0, meters.get("paymesh.provider.healthy").tag("provider", "ALPHA").gauge().value());
    }
}
