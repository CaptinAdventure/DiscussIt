package com.discussit.gateway;

import com.discussit.common.messaging.CommandType;
import com.discussit.common.messaging.Event;
import com.discussit.common.messaging.EventType;
import com.discussit.common.security.AuthenticatedUser;
import com.discussit.common.security.InvalidTokenException;
import com.discussit.common.security.JwtVerifier;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Client protocol (JSON text frames):
 * <pre>
 *  → {"type":"IDENTIFY","token":"&lt;jwt&gt;"}                        must be the first frame
 *  → {"type":"PING"}
 *  → {"type":"SEND_MESSAGE","nonce":"1","guildId":5,"payload":{...}}  any {@link CommandType}
 *  ← {"type":"READY"|"MESSAGE_CREATED"|...,"nonce":"1","guildId":5,"payload":{...}}
 * </pre>
 */
@Component
public class GatewayWebSocketHandler extends TextWebSocketHandler {

    static final CloseStatus AUTH_FAILED = new CloseStatus(4001, "Authentication failed");
    static final CloseStatus IDENTIFY_TIMEOUT = new CloseStatus(4002, "Identify timeout");
    static final CloseStatus RATE_LIMITED = new CloseStatus(4008, "Rate limited");

    private static final Logger log = LoggerFactory.getLogger(GatewayWebSocketHandler.class);
    private static final String CLIENT_KEY = "discussit.client";

    private final JwtVerifier verifier;
    private final SessionRegistry registry;
    private final CommandRouter router;
    private final PresenceService presence;
    private final NotificationInbox inbox;
    private final TaskScheduler scheduler;
    private final GatewayProperties properties;
    private final ObjectMapper mapper;
    private final Map<String, ClientSession> clients = new ConcurrentHashMap<>();

    public GatewayWebSocketHandler(JwtVerifier verifier, SessionRegistry registry, CommandRouter router,
                                   PresenceService presence, NotificationInbox inbox, TaskScheduler scheduler,
                                   GatewayProperties properties, ObjectMapper mapper) {
        this.verifier = verifier;
        this.registry = registry;
        this.router = router;
        this.presence = presence;
        this.inbox = inbox;
        this.scheduler = scheduler;
        this.properties = properties;
        this.mapper = mapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        scheduler.schedule(() -> {
            if (session.isOpen() && !clients.containsKey(session.getId())) {
                closeQuietly(session, IDENTIFY_TIMEOUT);
            }
        }, Instant.now().plus(properties.identifyTimeout()));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        JsonNode frame;
        try {
            frame = mapper.readTree(message.getPayload());
        } catch (JsonProcessingException e) {
            frame = null;
        }
        String type = frame == null ? "" : frame.path("type").asText("");
        ClientSession client = clients.get(session.getId());
        if (client == null) {
            identify(session, type, frame);
            return;
        }
        if ("PING".equals(type)) {
            client.send(json(new Event(EventType.PONG, null, null, null)));
            return;
        }
        String nonce = frame == null ? null : frame.path("nonce").asText(null);
        if (!client.rateLimiter().tryAcquire()) {
            client.close(RATE_LIMITED);
            return;
        }
        CommandType commandType;
        try {
            commandType = CommandType.valueOf(type);
        } catch (IllegalArgumentException e) {
            sendError(client, nonce, null, "INVALID", "Unknown command");
            return;
        }
        Long guildId = frame.hasNonNull("guildId") ? frame.get("guildId").asLong() : null;
        try {
            router.route(client.user(), commandType, nonce, guildId, frame.get("payload"));
        } catch (CommandRejectedException e) {
            sendError(client, nonce, guildId, e.code(), e.getMessage());
        } catch (AmqpException | DataAccessException e) {
            log.warn("Unable to route {}: {}", commandType, e.getMessage());
            sendError(client, nonce, guildId, "UNAVAILABLE", "Service temporarily unavailable");
        }
    }

    private void identify(WebSocketSession session, String type, JsonNode frame) {
        if (!"IDENTIFY".equals(type)) {
            closeQuietly(session, AUTH_FAILED);
            return;
        }
        AuthenticatedUser user;
        try {
            user = verifier.verify(frame.path("token").asText(null));
        } catch (InvalidTokenException e) {
            closeQuietly(session, AUTH_FAILED);
            return;
        }
        ClientSession client = new ClientSession(session, user,
                new RateLimiter(properties.commandsPerSecond(), properties.commandBurst()));
        clients.put(session.getId(), client);
        session.getAttributes().put(CLIENT_KEY, client);
        List<Long> guildIds = registry.register(client);
        presence.online(client);

        ObjectNode ready = mapper.createObjectNode();
        ready.put("userId", user.userId());
        ready.put("username", user.username());
        ready.set("guildIds", mapper.valueToTree(guildIds));
        ArrayNode notifications = ready.putArray("notifications");
        for (String pending : inbox.drain(user.userId())) {
            try {
                notifications.add(mapper.readTree(pending));
            } catch (JsonProcessingException ignored) {
                // skip malformed entry
            }
        }
        client.send(json(new Event(EventType.READY, null, null, ready)));
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        ClientSession client = clients.remove(session.getId());
        if (client != null) {
            registry.unregister(client);
            presence.offline(client);
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.debug("Transport error on {}: {}", session.getId(), exception.getMessage());
    }

    private void sendError(ClientSession client, String nonce, Long guildId, String code, String message) {
        client.send(json(new Event(EventType.ERROR, nonce, guildId,
                mapper.valueToTree(Map.of("code", code, "message", message)))));
    }

    private String json(Event event) {
        try {
            return mapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void closeQuietly(WebSocketSession session, CloseStatus status) {
        try {
            session.close(status);
        } catch (IOException ignored) {
            // already closed
        }
    }
}
