package com.discussit.chat.service;

import com.discussit.common.messaging.RedisKeys;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Redis directory read by the gateways: which shard owns a guild, which guild an invite points to,
 * and which guilds a user belongs to (so gateways know which event streams to subscribe to).
 */
@Component
public class GuildDirectory {

    private final StringRedisTemplate redis;

    public GuildDirectory(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void registerGuild(long guildId, int shardId) {
        AfterCommit.run(() -> redis.opsForHash().put(RedisKeys.GUILD_SHARDS, Long.toString(guildId), Integer.toString(shardId)));
    }

    public void registerInvite(String code, long guildId) {
        AfterCommit.run(() -> redis.opsForHash().put(RedisKeys.INVITES, code, Long.toString(guildId)));
    }

    public void addMember(long userId, long guildId) {
        AfterCommit.run(() -> redis.opsForSet().add(RedisKeys.userGuilds(userId), Long.toString(guildId)));
    }

    public void removeMember(long userId, long guildId) {
        AfterCommit.run(() -> redis.opsForSet().remove(RedisKeys.userGuilds(userId), Long.toString(guildId)));
    }
}
