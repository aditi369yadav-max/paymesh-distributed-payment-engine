package io.paymesh.core.platform.ratelimit;

import io.paymesh.core.platform.error.ApiException;
import io.paymesh.core.platform.security.SecurityProperties;
import io.paymesh.domain.algorithms.SlidingWindowRateLimiter;
import java.time.Duration;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Slows password guessing. Per instance for now; Redis makes it shared in a later phase. */
@Component
public class AuthRateLimiter {

    private final SlidingWindowRateLimiter limiter;

    public AuthRateLimiter(SecurityProperties properties) {
        this.limiter = new SlidingWindowRateLimiter(
                properties.authRequestsPerMinute(), Duration.ofMinutes(1), System::nanoTime);
    }

    public void check(String key) {
        if (!limiter.tryAcquire(key)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Too many attempts, try again later");
        }
    }

    @Scheduled(fixedDelayString = "PT5M")
    void evictIdleKeys() {
        limiter.evictIdle();
    }
}
