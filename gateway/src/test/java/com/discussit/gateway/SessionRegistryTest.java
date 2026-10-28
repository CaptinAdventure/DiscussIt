package com.discussit.gateway;

import com.discussit.common.messaging.RedisKeys;
import com.discussit.common.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.socket.WebSocketSession;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SessionRegistryTest {

    private final AmqpAdmin admin = mock(AmqpAdmin.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final SetOperations<String, String> sets = mock(SetOperations.class);
    private SessionRegistry registry;

    @BeforeEach
    void setUp() {
        when(redis.opsForSet()).thenReturn(sets);
        when(sets.members(RedisKeys.userGuilds(1))).thenReturn(Set.of("10", "11"));
        when(sets.members(RedisKeys.userGuilds(2))).thenReturn(Set.of("10"));
        registry = new SessionRegistry(admin, new Queue("gateway.test", false, true, true), redis, mock(ConnectionFactory.class));
    }

    @Test
    void bindsEachRoutingKeyOnceAndUnbindsWhenLastSessionLeaves() {
        ClientSession a1 = session(1, "a1");
        ClientSession a2 = session(1, "a2");
        ClientSession b = session(2, "b");

        assertThat(registry.register(a1)).containsExactly(10L, 11L);
        registry.register(a2);
        registry.register(b);

        verify(admin, times(1)).declareBinding(key("user.1"));
        verify(admin, times(1)).declareBinding(key("guild.10"));
        verify(admin, times(1)).declareBinding(key("guild.11"));

        registry.unregister(a1);
        verify(admin, never()).removeBinding(any());

        registry.unregister(a2);
        verify(admin).removeBinding(key("user.1"));
        verify(admin).removeBinding(key("guild.11"));
        verify(admin, never()).removeBinding(key("guild.10"));

        registry.unregister(b);
        verify(admin).removeBinding(key("guild.10"));
    }

    @Test
    void subscribeAndUnsubscribeOnMembershipChanges() {
        registry.register(session(2, "b"));

        registry.subscribe(2, 20);
        verify(admin).declareBinding(key("guild.20"));

        registry.unsubscribe(2, 20);
        verify(admin).removeBinding(key("guild.20"));

        // users without a local session are ignored
        registry.subscribe(3, 30);
        verify(admin, never()).declareBinding(key("guild.30"));
    }

    private static Binding key(String routingKey) {
        return argThat(b -> b != null && b.getRoutingKey().equals(routingKey));
    }

    private static ClientSession session(long userId, String id) {
        WebSocketSession ws = mock(WebSocketSession.class);
        when(ws.getId()).thenReturn(id);
        return new ClientSession(ws, new AuthenticatedUser(userId, "u" + userId), new RateLimiter(5, 5));
    }
}
