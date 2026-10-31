package com.discussit.gateway;

import com.discussit.common.security.AuthenticatedUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

import java.io.IOException;

/**
 * An authenticated client connection. Sends are thread-safe and bounded so a slow client cannot exhaust memory.
 */
public class ClientSession {

    private static final Logger log = LoggerFactory.getLogger(ClientSession.class);
    private static final int SEND_TIME_LIMIT_MS = 10_000;
    private static final int BUFFER_LIMIT_BYTES = 512 * 1024;

    private final WebSocketSession session;
    private final AuthenticatedUser user;
    private final RateLimiter rateLimiter;

    public ClientSession(WebSocketSession session, AuthenticatedUser user, RateLimiter rateLimiter) {
        this.session = new ConcurrentWebSocketSessionDecorator(session, SEND_TIME_LIMIT_MS, BUFFER_LIMIT_BYTES,
                ConcurrentWebSocketSessionDecorator.OverflowStrategy.TERMINATE);
        this.user = user;
        this.rateLimiter = rateLimiter;
    }

    public String id() {
        return session.getId();
    }

    public AuthenticatedUser user() {
        return user;
    }

    public RateLimiter rateLimiter() {
        return rateLimiter;
    }

    public boolean isOpen() {
        return session.isOpen();
    }

    public void send(String json) {
        if (!session.isOpen()) {
            return;
        }
        try {
            session.sendMessage(new TextMessage(json));
        } catch (IOException | RuntimeException e) {
            log.debug("Dropping message for session {}: {}", id(), e.getMessage());
            close(CloseStatus.SESSION_NOT_RELIABLE);
        }
    }

    public void close(CloseStatus status) {
        try {
            session.close(status);
        } catch (IOException ignored) {
            // already closed
        }
    }
}
