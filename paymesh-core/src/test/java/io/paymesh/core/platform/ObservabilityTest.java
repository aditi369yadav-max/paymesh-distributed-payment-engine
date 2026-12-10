package io.paymesh.core.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.paymesh.core.IntegrationTest;
import io.paymesh.core.platform.error.ApiException;
import io.paymesh.core.platform.ratelimit.RateLimiter;
import io.paymesh.core.platform.security.SecurityProperties;
import io.paymesh.core.routing.ProviderRouting;
import io.paymesh.domain.payment.AttemptOutcome;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;

class ObservabilityTest extends IntegrationTest {

    @Autowired RateLimiter limiter;
    @Autowired ProviderRouting routing;
    @Autowired StringRedisTemplate redis;

    @Test
    void prometheusSeesTheMetricsTheDashboardUses() throws Exception {
        routing.tryAcquire("ALPHA");
        routing.observe("ALPHA", AttemptOutcome.SUCCESS, Duration.ofMillis(20));
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());

        String scraped = mvc.perform(get("/actuator/prometheus")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        for (String name : new String[] {
                "paymesh_payments_settled_total", "paymesh_provider_calls_seconds_bucket",
                "paymesh_provider_circuit_open", "paymesh_provider_healthy", "paymesh_outbox_unpublished",
                "paymesh_payments_unfinished", "paymesh_reconciliation_mismatches",
                "http_server_requests_seconds_bucket", "jvm_memory_used_bytes"}) {
            assertTrue(scraped.contains(name), name);
        }
    }

    @Test
    void theLimitIsCountedInRedis() {
        String user = UUID.randomUUID().toString();
        for (int i = 0; i < 120; i++) {
            limiter.checkPayment(user);
        }
        assertEquals(429, assertThrows(ApiException.class, () -> limiter.checkPayment(user)).status().value());
        assertEquals(120L, redis.opsForZSet().size("paymesh:rl:payment:" + user));
    }

    @Test
    void withRedisDownTheLimitStillApplies() {
        StringRedisTemplate broken = mock(StringRedisTemplate.class, call -> {
            throw new IllegalStateException("redis down");
        });
        SecurityProperties properties =
                new SecurityProperties("x".repeat(32), Duration.ofMinutes(1), 2, 2, null, null);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        RateLimiter fallback = new RateLimiter(broken, properties, meters);

        fallback.checkAuth("a");
        fallback.checkAuth("a");

        assertThrows(ApiException.class, () -> fallback.checkAuth("a"));
        assertEquals(3, meters.counter("paymesh.ratelimit.fallback").count());
    }

    @Test
    void requestsGetAnIdAndUnsafeOnesAreReplaced() throws Exception {
        mvc.perform(get("/actuator/health").header("X-Request-Id", "abc-123"))
                .andExpect(header().string("X-Request-Id", "abc-123"));
        String replaced = mvc.perform(get("/actuator/health").header("X-Request-Id", "bad value\n"))
                .andReturn().getResponse().getHeader("X-Request-Id");
        assertEquals(36, replaced.length());
    }
}
