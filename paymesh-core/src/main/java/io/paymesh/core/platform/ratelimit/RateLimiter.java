package io.paymesh.core.platform.ratelimit;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.paymesh.core.platform.error.ApiException;
import io.paymesh.core.platform.security.SecurityProperties;
import io.paymesh.domain.algorithms.SlidingWindowRateLimiter;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Sliding window limits shared through Redis. If Redis fails, each instance falls back to its own
 * in-memory window: limits become looser across instances, but the service keeps working.
 */
@Component
public class RateLimiter {

    private static final Duration WINDOW = Duration.ofMinutes(1);
    private static final RedisScript<Long> SCRIPT =
            new DefaultRedisScript<>(read("redis/sliding_window.lua"), Long.class);

    private final StringRedisTemplate redis;
    private final SecurityProperties properties;
    private final Counter fallbacks;
    private final ConcurrentHashMap<Integer, SlidingWindowRateLimiter> local = new ConcurrentHashMap<>();

    public RateLimiter(StringRedisTemplate redis, SecurityProperties properties, MeterRegistry meters) {
        this.redis = redis;
        this.properties = properties;
        this.fallbacks = meters.counter("paymesh.ratelimit.fallback");
    }

    /** Registration and login: slows password guessing. */
    public void checkAuth(String key) {
        check(key, properties.authRequestsPerMinute());
    }

    public void checkPayment(String userId) {
        check("payment:" + userId, properties.paymentRequestsPerMinute());
    }

    private void check(String key, int limit) {
        if (!allowed(key, limit)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Too many requests, try again later");
        }
    }

    private boolean allowed(String key, int limit) {
        try {
            Long answer = redis.execute(SCRIPT, List.of("paymesh:rl:" + key),
                    Integer.toString(limit), Long.toString(WINDOW.toMillis()), UUID.randomUUID().toString());
            return Long.valueOf(1).equals(answer);
        } catch (RuntimeException e) {
            fallbacks.increment();
            return local.computeIfAbsent(limit, l -> new SlidingWindowRateLimiter(l, WINDOW, System::nanoTime))
                    .tryAcquire(key);
        }
    }

    @Scheduled(fixedDelayString = "PT5M")
    void evictIdleKeys() {
        local.values().forEach(SlidingWindowRateLimiter::evictIdle);
    }

    private static String read(String path) {
        try (var in = new ClassPathResource(path).getInputStream()) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
