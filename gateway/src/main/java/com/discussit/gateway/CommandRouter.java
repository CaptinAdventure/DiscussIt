package com.discussit.gateway;

import com.discussit.common.messaging.Command;
import com.discussit.common.messaging.CommandType;
import com.discussit.common.messaging.RedisKeys;
import com.discussit.common.messaging.Topology;
import com.discussit.common.security.AuthenticatedUser;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Forwards a client command to the chat-service shard that owns the target guild. The gateway does no
 * authorization beyond the JWT: ACL checks happen on the owning shard.
 */
@Component
public class CommandRouter {

    private final StringRedisTemplate redis;
    private final RabbitTemplate rabbit;

    public CommandRouter(StringRedisTemplate redis, RabbitTemplate rabbit) {
        this.redis = redis;
        this.rabbit = rabbit;
    }

    public void route(AuthenticatedUser user, CommandType type, String nonce, Long guildId, JsonNode payload) {
        String routingKey;
        Long target = guildId;
        if (type == CommandType.CREATE_GUILD) {
            routingKey = Topology.PLACEMENT_KEY;
            target = null;
        } else {
            if (type == CommandType.JOIN_GUILD) {
                target = resolveInvite(payload == null ? null : payload.path("inviteCode").asText(null));
            } else if (target == null) {
                throw new CommandRejectedException("INVALID", "guildId is required");
            }
            routingKey = Topology.shardKey(shardOf(target));
        }
        rabbit.convertAndSend(Topology.COMMANDS_EXCHANGE, routingKey,
                new Command(type, nonce, user.userId(), user.username(), target, payload));
    }

    private long resolveInvite(String code) {
        Object guildId = code == null || code.isBlank() ? null : redis.opsForHash().get(RedisKeys.INVITES, code);
        if (guildId == null) {
            throw new CommandRejectedException("NOT_FOUND", "Invite not found");
        }
        return Long.parseLong(guildId.toString());
    }

    private int shardOf(long guildId) {
        Object shard = redis.opsForHash().get(RedisKeys.GUILD_SHARDS, Long.toString(guildId));
        if (shard == null) {
            throw new CommandRejectedException("NOT_FOUND", "Guild not found");
        }
        return Integer.parseInt(shard.toString());
    }
}
