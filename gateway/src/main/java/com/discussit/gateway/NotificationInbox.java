package com.discussit.gateway;

import com.discussit.common.messaging.RedisKeys;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Web notifications queued by the notification-service while the user was offline; delivered in READY.
 */
@Component
public class NotificationInbox {

    private final StringRedisTemplate redis;

    public NotificationInbox(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @SuppressWarnings("unchecked")
    public List<String> drain(long userId) {
        String key = RedisKeys.notificationInbox(userId);
        List<Object> results = redis.execute(new SessionCallback<>() {
            @Override
            public List<Object> execute(RedisOperations operations) throws DataAccessException {
                operations.multi();
                operations.opsForList().range(key, 0, -1);
                operations.delete(key);
                return operations.exec();
            }
        });
        if (results == null || results.isEmpty() || results.get(0) == null) {
            return List.of();
        }
        return (List<String>) results.get(0);
    }
}
