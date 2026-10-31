package com.discussit.common.messaging;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Private reply to one gateway request. Setup data is delivered only to that request's ClientSession.
 */
public record MediaGatewayResponse(String requestId, EventType eventType, JsonNode payload,
                                  String errorCode, String errorMessage) {

    public static MediaGatewayResponse error(String requestId, String code, String message) {
        return new MediaGatewayResponse(requestId, EventType.ERROR, null, code, message);
    }
}
