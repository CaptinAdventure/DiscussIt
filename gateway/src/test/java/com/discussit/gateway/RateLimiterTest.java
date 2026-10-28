package com.discussit.gateway;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimiterTest {

    @Test
    void allowsBurstThenRefills() {
        RateLimiter limiter = new RateLimiter(2, 3);
        long t = System.nanoTime();

        assertThat(limiter.tryAcquire(t)).isTrue();
        assertThat(limiter.tryAcquire(t)).isTrue();
        assertThat(limiter.tryAcquire(t)).isTrue();
        assertThat(limiter.tryAcquire(t)).isFalse();
        assertThat(limiter.tryAcquire(t + 500_000_000L)).isTrue();
    }
}
