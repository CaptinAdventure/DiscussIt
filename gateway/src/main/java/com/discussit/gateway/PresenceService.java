package com.discussit.gateway;

import com.discussit.common.messaging.RedisKeys;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Publishes which users are online so the notification-service knows who is offline.
 * Each session is a member of a per-user sorted set scored by its last heartbeat; a crashed pod's sessions
 * simply stop being refreshed and age out.
 */
@Component
public class PresenceService {

    private static final Duration KEY_TTL = Duration.ofMillis(RedisKeys.PRESENCE_TTL_MILLIS * 2);

    private final StringRedisTemplate redis;
    private final SessionRegistry registry;

    public PresenceService(StringRedisTemplate redis, SessionRegistry registry) {
        this.redis = redis;
        this.registry = registry;
    }

    public void online(ClientSession session) {
        touch(session, System.currentTimeMillis());
    }

    public void offline(ClientSession session) {
        redis.opsForZSet().remove(RedisKeys.presence(session.user().userId()), session.id());
    }

    @Scheduled(fixedDelay = 30_000)
    void heartbeat() {
        long now = System.currentTimeMillis();
        registry.allSessions().forEach(session -> touch(session, now));
    }

    private void touch(ClientSession session, long now) {
        String key = RedisKeys.presence(session.user().userId());
        redis.opsForZSet().add(key, session.id(), now);
        redis.opsForZSet().removeRangeByScore(key, 0, now - RedisKeys.PRESENCE_TTL_MILLIS);
        redis.expire(key, KEY_TTL);
    }
}
