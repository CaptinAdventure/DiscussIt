package com.discussit.gateway;

import com.discussit.common.messaging.RedisKeys;
import com.discussit.common.messaging.Topology;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Tracks the sessions connected to this gateway pod and keeps the pod's RabbitMQ queue bound to exactly the
 * routing keys it needs: {@code user.{id}} for every connected user and {@code guild.{id}} for every guild at
 * least one connected user belongs to.
 */
@Component
public class SessionRegistry {

    private final AmqpAdmin admin;
    private final Queue queue;
    private final StringRedisTemplate redis;

    private final Map<Long, Set<ClientSession>> sessionsByUser = new ConcurrentHashMap<>();
    /** guildId -> locally connected member user ids. Guarded by {@code this}. */
    private final Map<Long, Set<Long>> guildMembers = new HashMap<>();
    /** userId -> guild ids subscribed for that user. Guarded by {@code this}. */
    private final Map<Long, Set<Long>> userGuilds = new HashMap<>();

    public SessionRegistry(AmqpAdmin admin, Queue gatewayQueue, StringRedisTemplate redis,
                           ConnectionFactory connectionFactory) {
        this.admin = admin;
        this.queue = gatewayQueue;
        this.redis = redis;
        // The queue is exclusive to the connection: after a reconnect it is recreated without bindings.
        connectionFactory.addConnectionListener(connection -> rebindAll());
    }

    /**
     * Registers a freshly identified session and returns the guild ids the user belongs to.
     */
    public List<Long> register(ClientSession session) {
        long userId = session.user().userId();
        Set<String> guildIds = redis.opsForSet().members(RedisKeys.userGuilds(userId));
        List<Long> guilds = guildIds == null ? List.of() : guildIds.stream().map(Long::parseLong).sorted().toList();
        synchronized (this) {
            Set<ClientSession> sessions = sessionsByUser.computeIfAbsent(userId, id -> new CopyOnWriteArraySet<>());
            if (sessions.isEmpty()) {
                bind(Topology.userKey(userId));
            }
            sessions.add(session);
            guilds.forEach(guildId -> subscribe(userId, guildId));
        }
        return guilds;
    }

    public synchronized void unregister(ClientSession session) {
        long userId = session.user().userId();
        Set<ClientSession> sessions = sessionsByUser.get(userId);
        if (sessions == null || !sessions.remove(session) || !sessions.isEmpty()) {
            return;
        }
        sessionsByUser.remove(userId);
        unbind(Topology.userKey(userId));
        for (Long guildId : Set.copyOf(userGuilds.getOrDefault(userId, Set.of()))) {
            unsubscribe(userId, guildId);
        }
    }

    public synchronized void subscribe(long userId, long guildId) {
        if (!sessionsByUser.containsKey(userId)) {
            return;
        }
        userGuilds.computeIfAbsent(userId, id -> new HashSet<>()).add(guildId);
        Set<Long> members = guildMembers.computeIfAbsent(guildId, id -> new HashSet<>());
        if (members.isEmpty()) {
            bind(Topology.guildKey(guildId));
        }
        members.add(userId);
    }

    public synchronized void unsubscribe(long userId, long guildId) {
        Set<Long> guilds = userGuilds.get(userId);
        if (guilds != null) {
            guilds.remove(guildId);
            if (guilds.isEmpty()) {
                userGuilds.remove(userId);
            }
        }
        Set<Long> members = guildMembers.get(guildId);
        if (members != null && members.remove(userId) && members.isEmpty()) {
            guildMembers.remove(guildId);
            unbind(Topology.guildKey(guildId));
        }
    }

    public void sendToUser(long userId, String json) {
        sessionsByUser.getOrDefault(userId, Set.of()).forEach(s -> s.send(json));
    }

    public void sendToGuild(long guildId, String json) {
        Set<Long> members;
        synchronized (this) {
            members = Set.copyOf(guildMembers.getOrDefault(guildId, Set.of()));
        }
        members.forEach(userId -> sendToUser(userId, json));
    }

    public List<ClientSession> allSessions() {
        return sessionsByUser.values().stream().flatMap(Set::stream).toList();
    }

    private synchronized void rebindAll() {
        admin.declareQueue(queue);
        sessionsByUser.keySet().forEach(userId -> bind(Topology.userKey(userId)));
        guildMembers.keySet().forEach(guildId -> bind(Topology.guildKey(guildId)));
    }

    private void bind(String routingKey) {
        admin.declareBinding(binding(routingKey));
    }

    private void unbind(String routingKey) {
        admin.removeBinding(binding(routingKey));
    }

    private Binding binding(String routingKey) {
        return new Binding(queue.getName(), Binding.DestinationType.QUEUE, Topology.EVENTS_EXCHANGE, routingKey, null);
    }
}
