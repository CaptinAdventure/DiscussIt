package com.discussit.notification;

import com.discussit.common.messaging.MentionNotification;
import com.discussit.common.messaging.RedisKeys;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Queues a web notification in the user's Redis inbox. The gateway hands the inbox to the browser in READY,
 * where it is shown with the browser Notification API.
 */
@Component
public class WebNotificationSender {

    static final int MAX_PENDING = 100;
    private static final Duration RETENTION = Duration.ofDays(30);

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;

    public WebNotificationSender(StringRedisTemplate redis, ObjectMapper mapper) {
        this.redis = redis;
        this.mapper = mapper;
    }

    public void send(long userId, MentionNotification mention) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("kind", "MENTION");
        body.put("guildId", mention.guildId());
        body.put("guildName", mention.guildName());
        body.put("channelId", mention.channelId());
        body.put("channelName", mention.channelName());
        body.put("messageId", mention.messageId());
        body.put("authorName", mention.authorName());
        body.put("excerpt", mention.excerpt());
        body.put("createdAt", Instant.now().toString());
        String key = RedisKeys.notificationInbox(userId);
        try {
            redis.opsForList().rightPush(key, mapper.writeValueAsString(body));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        redis.opsForList().trim(key, -MAX_PENDING, -1);
        redis.expire(key, RETENTION);
    }
}
