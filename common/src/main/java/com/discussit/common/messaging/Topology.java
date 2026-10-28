package com.discussit.common.messaging;

/**
 * RabbitMQ topology shared by every service.
 *
 * <pre>
 *  browser ──ws──▶ gateway ──(discussit.commands, direct)──▶ chat-service shard N   (key "shard.N")
 *                                                       └──▶ any chat-service       (key "placement")
 *  chat-service ──(discussit.events, topic)──▶ gateways  (keys "guild.{id}", "user.{id}")
 *                                       └──▶ notification-service (key "notify.mention")
 *  C++ MCU ──(discussit.media, direct, request/reply)──▶ media-service (key "media.rpc")
 * </pre>
 */
public final class Topology {

    public static final String COMMANDS_EXCHANGE = "discussit.commands";
    public static final String EVENTS_EXCHANGE = "discussit.events";
    public static final String MEDIA_EXCHANGE = "discussit.media";

    /** Commands that do not target an existing guild (guild creation); consumed by any chat-service pod. */
    public static final String PLACEMENT_KEY = "placement";
    public static final String PLACEMENT_QUEUE = "chat.placement";

    public static final String NOTIFY_MENTION_KEY = "notify.mention";
    public static final String NOTIFY_MENTION_QUEUE = "notifications.mentions";

    public static final String MEDIA_RPC_KEY = "media.rpc";
    public static final String MEDIA_RPC_QUEUE = "media.rpc";

    private Topology() {
    }

    public static String shardKey(int shardId) {
        return "shard." + shardId;
    }

    public static String shardQueue(int shardId) {
        return "chat.shard." + shardId;
    }

    public static String guildKey(long guildId) {
        return "guild." + guildId;
    }

    public static String userKey(long userId) {
        return "user." + userId;
    }

    public static String gatewayQueue(String nodeId) {
        return "gateway." + nodeId;
    }
}
