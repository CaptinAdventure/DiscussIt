package com.discussit.common.messaging;

/**
 * Redis keys shared between services.
 */
public final class RedisKeys {

    /** Hash: guildId -> shardId. Written by the owning chat-service shard, read by gateways. */
    public static final String GUILD_SHARDS = "guild:shards";

    /** Hash: invite code -> guildId. */
    public static final String INVITES = "guild:invites";

    /** How long a presence heartbeat is considered valid. Gateways refresh well within this window. */
    public static final long PRESENCE_TTL_MILLIS = 90_000;

    private RedisKeys() {
    }

    /** Set of guild ids the user is a member of. Maintained by chat-service, read by gateways. */
    public static String userGuilds(long userId) {
        return "user:" + userId + ":guilds";
    }

    /**
     * Sorted set of the user's live WebSocket sessions (member = session id, score = last heartbeat epoch ms).
     * A user is online when at least one score is newer than {@link #PRESENCE_TTL_MILLIS}.
     */
    public static String presence(long userId) {
        return "presence:" + userId;
    }

    /** List of JSON web notifications waiting for the user's next connection. */
    public static String notificationInbox(long userId) {
        return "notifications:" + userId;
    }

    /** Throttle key so an offline user receives at most one email per window. */
    public static String emailThrottle(long userId) {
        return "notifications:" + userId + ":email-throttle";
    }

    /** Set of user ids currently connected to a voice channel through an MCU. */
    public static String voiceParticipants(long channelId) {
        return "voice:" + channelId + ":participants";
    }
}
