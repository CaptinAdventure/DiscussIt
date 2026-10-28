package com.discussit.common.messaging;

/**
 * Commands a client may send through a gateway. All of them are processed by chat-service.
 */
public enum CommandType {
    /** payload: {name}. Routed to {@link Topology#PLACEMENT_KEY}; the receiving shard becomes the owner. */
    CREATE_GUILD(false),
    /** payload: {inviteCode}. The gateway resolves the invite to a guild before routing. */
    JOIN_GUILD(false),
    LEAVE_GUILD(true),
    /** payload: {userId}. */
    KICK_MEMBER(true),
    FETCH_GUILD(true),
    /** payload: {}. Replies with INVITE_CREATED. */
    CREATE_INVITE(true),
    /** payload: {name, type: TEXT|VOICE}. */
    CREATE_CHANNEL(true),
    /** payload: {channelId, content}. Mentions use the {@code <@userId>} syntax. */
    SEND_MESSAGE(true),
    /** payload: {channelId, before?, limit?}. */
    FETCH_MESSAGES(true),
    /** payload: {channelId?, subjectType: EVERYONE|USER, subjectId?, allow: [..], deny: [..]}. */
    SET_ACL(true),
    /** payload: {title, tagline, description, accentColor, bannerUrl, published}. */
    UPDATE_PAGE(true);

    private final boolean requiresGuild;

    CommandType(boolean requiresGuild) {
        this.requiresGuild = requiresGuild;
    }

    /** Whether the client must supply a guildId (used by the gateway to pick the owning shard). */
    public boolean requiresGuild() {
        return requiresGuild;
    }
}
