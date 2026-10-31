package com.discussit.media;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestBody;
import jakarta.servlet.http.HttpServletRequest;

import java.util.Collections;

@RestController
@RequestMapping("/internal/streaming-server/v2")
public class StreamingCallbackController {
    private final StreamingCallbackService callbacks;

    public StreamingCallbackController(StreamingCallbackService callbacks) {
        this.callbacks = callbacks;
    }

    @PostMapping(path = "/callback", consumes = "application/json")
    public ResponseEntity<Void> callback(
            @RequestHeader("X-Streaming-Timestamp") String timestamp,
            @RequestHeader("X-Streaming-Event-Id") String eventId,
            @RequestHeader("X-Streaming-Key-Id") String keyId,
            @RequestHeader("X-Streaming-Signature") String signature,
            @RequestBody byte[] rawBody,
            HttpServletRequest request) {
        if (!callbacks.sourceAllowed(request.getRemoteAddr(),
                Collections.list(request.getHeaders("X-Forwarded-For")))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        try {
            callbacks.receive(timestamp, eventId, keyId, signature, rawBody);
            return ResponseEntity.noContent().build();
        } catch (StreamingCallbackService.InvalidCallbackException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        } catch (RuntimeException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
    }
}
