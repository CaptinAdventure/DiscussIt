package com.discussit.common.messaging;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * An event delivered to clients. {@code nonce} echoes the command that caused it (only on direct replies).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Event(EventType type, String nonce, Long guildId, JsonNode payload) {
}
