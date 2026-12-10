package io.paymesh.domain.algorithms;

import java.time.Duration;
import java.util.random.RandomGenerator;

/** Exponential backoff with jitter: a random delay between half the step and the full step. */
public record Backoff(Duration base, Duration cap) {

    public Backoff {
        if (base.toMillis() < 2 || cap.compareTo(base) < 0) {
            throw new IllegalArgumentException("need base >= 2ms and cap >= base");
        }
    }

    public Duration delay(int attempt, RandomGenerator random) {
        if (attempt < 1) {
            throw new IllegalArgumentException("attempt starts at 1");
        }
        long step = base.toMillis();
        for (int i = 1; i < attempt && step < cap.toMillis(); i++) {
            step = step > cap.toMillis() / 2 ? cap.toMillis() : step * 2;
        }
        return Duration.ofMillis(random.nextLong(step / 2, step + 1));
    }
}
