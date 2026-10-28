package com.discussit.notification;

import com.discussit.common.messaging.RedisKeys;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Reads the presence sorted sets maintained by the gateways.
 */
@Component
public class PresenceChecker {

    private final StringRedisTemplate redis;

    public PresenceChecker(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public boolean isOnline(long userId) {
        long since = System.currentTimeMillis() - RedisKeys.PRESENCE_TTL_MILLIS;
        Long live = redis.opsForZSet().count(RedisKeys.presence(userId), since, Double.POSITIVE_INFINITY);
        return live != null && live > 0;
    }
}
