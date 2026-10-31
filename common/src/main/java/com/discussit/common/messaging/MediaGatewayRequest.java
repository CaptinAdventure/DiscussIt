package com.discussit.common.messaging;

/**
 * Private gateway-to-media-service request. Identity and connection fields are set by the gateway.
 */
public record MediaGatewayRequest(String requestId, Operation operation, long userId, String connectionId,
                                  long channelId, String resumeHandle) {
    public enum Operation {
        CONNECT,
        RESUME,
        LEAVE,
        FETCH_ROSTER,
        ABANDON
    }
}
