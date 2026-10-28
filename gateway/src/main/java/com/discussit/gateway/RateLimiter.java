package com.discussit.gateway;

/**
 * Token bucket limiting how many commands a single connection may send.
 */
public class RateLimiter {

    private final double ratePerNano;
    private final double capacity;
    private double tokens;
    private long last;

    public RateLimiter(int perSecond, int burst) {
        this.ratePerNano = perSecond / 1_000_000_000.0;
        this.capacity = burst;
        this.tokens = burst;
        this.last = System.nanoTime();
    }

    public synchronized boolean tryAcquire() {
        return tryAcquire(System.nanoTime());
    }

    synchronized boolean tryAcquire(long now) {
        tokens = Math.min(capacity, tokens + (now - last) * ratePerNano);
        last = now;
        if (tokens >= 1) {
            tokens -= 1;
            return true;
        }
        return false;
    }
}
