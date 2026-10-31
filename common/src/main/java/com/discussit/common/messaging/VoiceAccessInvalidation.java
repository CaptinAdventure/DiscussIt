package com.discussit.common.messaging;

import java.util.UUID;

/**
 * Durable DiscussIt-internal signal to re-read current ACLs for affected voice sessions.
 */
public record VoiceAccessInvalidation(UUID eventId, long guildId, Long channelId, Long userId, String reason) {
}
