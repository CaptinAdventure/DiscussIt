package com.discussit.common.messaging;

/**
 * Request sent by the C++ RTC-over-WebSocket MCU to media-service (request/reply over RabbitMQ).
 * The MCU validates the user's JWT itself and passes on the user id.
 */
public record MediaRequest(Type type, long userId, long channelId, String mcuNodeId) {

    public enum Type {
        JOIN,
        LEAVE
    }
}
