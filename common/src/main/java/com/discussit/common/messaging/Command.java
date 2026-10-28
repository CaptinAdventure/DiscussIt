package com.discussit.common.messaging;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * A client command as forwarded by a gateway. {@code userId}/{@code username} come from the validated JWT,
 * never from the client.
 */
public record Command(CommandType type, String nonce, long userId, String username, Long guildId, JsonNode payload) {
}
