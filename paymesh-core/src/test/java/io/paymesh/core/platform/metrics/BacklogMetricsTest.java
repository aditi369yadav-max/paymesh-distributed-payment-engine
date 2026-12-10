package io.paymesh.core.platform.metrics;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;

class BacklogMetricsTest {

    @Test
    void aDeadDatabaseIsAskedOnceNotOncePerGauge() {
        JdbcClient database = mock(JdbcClient.class);
        when(database.sql(anyString())).thenThrow(new DataAccessResourceFailureException("down"));
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        new BacklogMetrics(meters, database);

        meters.getMeters().forEach(meter -> meter.measure()
                .forEach(reading -> assertTrue(Double.isNaN(reading.getValue()))));

        verify(database, times(1)).sql(anyString());
    }
}
