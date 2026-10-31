package com.discussit.gateway;

import com.discussit.common.messaging.CommandType;
import com.discussit.common.messaging.Event;
import com.discussit.common.messaging.EventType;
import com.discussit.common.messaging.MediaGatewayRequest;
import com.discussit.common.messaging.MediaGatewayResponse;
import com.discussit.common.messaging.Topology;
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
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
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
import java.util.UUID;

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
    private final RabbitTemplate rabbit;
    private final TaskExecutor mediaCommandExecutor;
    private final Map<String, ClientSession> clients = new ConcurrentHashMap<>();
    private final Map<String, PendingMediaRequest> pendingMediaRequests = new ConcurrentHashMap<>();

    public GatewayWebSocketHandler(JwtVerifier verifier, SessionRegistry registry, CommandRouter router,
                                   PresenceService presence, NotificationInbox inbox, TaskScheduler scheduler,
                                   GatewayProperties properties, ObjectMapper mapper, RabbitTemplate rabbit,
                                   @Qualifier("mediaCommandExecutor") TaskExecutor mediaCommandExecutor) {
        this.verifier = verifier;
        this.registry = registry;
        this.router = router;
        this.presence = presence;
        this.inbox = inbox;
        this.scheduler = scheduler;
        this.properties = properties;
        this.mapper = mapper;
        this.rabbit = rabbit;
        this.mediaCommandExecutor = mediaCommandExecutor;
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
        if (isMediaCommand(commandType)) {
            dispatchMediaCommand(client, commandType, nonce, frame == null ? null : frame.get("payload"));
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
            pendingMediaRequests.entrySet().removeIf(entry -> entry.getValue().client() == client);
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

    private void dispatchMediaCommand(ClientSession client, CommandType type, String nonce, JsonNode payload) {
        JsonNode channelNode = payload == null ? null : payload.get("channelId");
        if (channelNode == null || !channelNode.canConvertToLong() || channelNode.asLong() <= 0) {
            sendError(client, nonce, null, "INVALID", "A valid channelId is required");
            return;
        }
        long channelId = channelNode.asLong();
        MediaGatewayRequest.Operation operation = switch (type) {
            case VOICE_CONNECT -> MediaGatewayRequest.Operation.CONNECT;
            case VOICE_RESUME -> MediaGatewayRequest.Operation.RESUME;
            case VOICE_LEAVE -> MediaGatewayRequest.Operation.LEAVE;
            case FETCH_VOICE_ROSTER -> MediaGatewayRequest.Operation.FETCH_ROSTER;
            default -> throw new IllegalArgumentException("Not a media command");
        };
        String resumeHandle = null;
        if (operation == MediaGatewayRequest.Operation.RESUME) {
            JsonNode handle = payload.get("resumeHandle");
            if (handle == null || !handle.isTextual() || handle.asText().isBlank() || handle.asText().length() > 256) {
                sendError(client, nonce, null, "INVALID", "A valid resumeHandle is required");
                return;
            }
            resumeHandle = handle.asText();
        }
        String requestId = UUID.randomUUID().toString();
        PendingMediaRequest pending = new PendingMediaRequest(client, nonce, channelId);
        pendingMediaRequests.put(requestId, pending);
        MediaGatewayRequest request = new MediaGatewayRequest(requestId, operation, client.user().userId(),
                client.id(), channelId, resumeHandle);
        try {
            mediaCommandExecutor.execute(() -> {
                MediaGatewayResponse response;
                try {
                    response = (MediaGatewayResponse) rabbit.convertSendAndReceive(
                            Topology.MEDIA_INTERNAL_EXCHANGE, Topology.MEDIA_COMMAND_KEY, request);
                } catch (AmqpException | ClassCastException e) {
                    response = MediaGatewayResponse.error(requestId, "UNAVAILABLE",
                            "Voice service temporarily unavailable");
                }
                PendingMediaRequest current = pendingMediaRequests.remove(requestId);
                if (current == null || current != pending || clients.get(client.id()) != client || !client.isOpen()) {
                    if (response != null && requestId.equals(response.requestId())
                            && response.eventType() == EventType.VOICE_SESSION) {
                        abandonProvisionedSession(requestId, client, channelId);
                    }
                    return;
                }
                if (response == null || !requestId.equals(response.requestId())) {
                    sendError(client, nonce, null, "UNAVAILABLE", "Voice service temporarily unavailable");
                    return;
                }
                if (response.eventType() == EventType.ERROR) {
                    sendError(client, nonce, null, response.errorCode(), response.errorMessage());
                    return;
                }
                client.send(json(new Event(response.eventType(), nonce, null, response.payload())));
            });
        } catch (RuntimeException e) {
            pendingMediaRequests.remove(requestId, pending);
            sendError(client, nonce, null, "UNAVAILABLE", "Voice service temporarily unavailable");
        }
    }

    private void abandonProvisionedSession(String requestId, ClientSession client, long channelId) {
        MediaGatewayRequest abandon = new MediaGatewayRequest(requestId, MediaGatewayRequest.Operation.ABANDON,
                client.user().userId(), client.id(), channelId, null);
        try {
            mediaCommandExecutor.execute(() -> {
                try {
                    rabbit.convertSendAndReceive(Topology.MEDIA_INTERNAL_EXCHANGE, Topology.MEDIA_COMMAND_KEY, abandon);
                } catch (AmqpException ignored) {
                    // The durable media lease bounds stale authorization if the service is unreachable.
                }
            });
        } catch (RuntimeException ignored) {
            // A closed connection cannot receive setup; the media lease remains the fail-closed backstop.
        }
    }

    private static boolean isMediaCommand(CommandType type) {
        return type == CommandType.VOICE_CONNECT || type == CommandType.VOICE_RESUME
                || type == CommandType.VOICE_LEAVE || type == CommandType.FETCH_VOICE_ROSTER;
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

    private record PendingMediaRequest(ClientSession client, String nonce, long channelId) {
    }
}
