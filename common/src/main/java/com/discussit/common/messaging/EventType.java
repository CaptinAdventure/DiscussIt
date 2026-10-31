package com.discussit.common.messaging;

/**
 * Events pushed to clients through the gateways.
 */
public enum EventType {
    /** Sent by the gateway after a successful IDENTIFY. */
    READY,
    /** Sent to a user who joined/created a guild; gateways subscribe to the guild's events. */
    GUILD_JOINED,
    /** Sent to a user who left a guild; gateways unsubscribe from the guild's events. */
    GUILD_LEFT,
    GUILD_STATE,
    MEMBER_JOINED,
    MEMBER_LEFT,
    CHANNEL_CREATED,
    MESSAGE_CREATED,
    MESSAGES,
    ACL_UPDATED,
    INVITE_CREATED,
    PAGE_UPDATED,
    VOICE_STATE,
    VOICE_SESSION,
    VOICE_ROSTER,
    ERROR,
    PONG
}
