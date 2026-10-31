package com.discussit.gateway;

import com.discussit.common.messaging.CommandType;
import com.discussit.common.messaging.EventType;
import com.discussit.common.messaging.MediaGatewayRequest;
import com.discussit.common.messaging.MediaGatewayResponse;
import com.discussit.common.messaging.Topology;
import com.discussit.common.security.AuthenticatedUser;
import com.discussit.common.security.JwtIssuer;
import com.discussit.common.security.JwtKeys;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.security.KeyPair;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.rabbitmq.listener.simple.auto-startup=false")
class GatewayWebSocketTest {

    private static final KeyPair KEYS = JwtKeys.generate();

    @DynamicPropertySource
    static void jwt(DynamicPropertyRegistry registry) {
        registry.add("discussit.gateway.jwt-public-key", () -> JwtKeys.toPem((RSAPublicKey) KEYS.getPublic()));
        registry.add("discussit.gateway.identify-timeout", () -> "1s");
    }

    @LocalServerPort
    int port;

    @Autowired
    ObjectMapper mapper;

    @MockitoBean
    SessionRegistry registry;

    @MockitoBean
    CommandRouter router;

    @MockitoBean
    PresenceService presence;

    @MockitoBean
    NotificationInbox inbox;

    @MockitoBean
    RabbitTemplate rabbit;

    @Test
    void validTokenGetsReadyAndCommandsAreRoutedAsThatUser() throws Exception {
        when(registry.register(any())).thenReturn(List.of(5L));
        when(inbox.drain(9)).thenReturn(List.of("{\"kind\":\"MENTION\"}"));
        Client client = connect();

        client.send("{\"type\":\"IDENTIFY\",\"token\":\"" + token(9, "carol") + "\"}");
        JsonNode ready = client.next();
        assertThat(ready.get("type").asText()).isEqualTo("READY");
        assertThat(ready.at("/payload/userId").asLong()).isEqualTo(9);
        assertThat(ready.at("/payload/guildIds/0").asLong()).isEqualTo(5);
        assertThat(ready.at("/payload/notifications/0/kind").asText()).isEqualTo("MENTION");

        client.send("{\"type\":\"PING\"}");
        assertThat(client.next().get("type").asText()).isEqualTo("PONG");

        client.send("{\"type\":\"SEND_MESSAGE\",\"nonce\":\"x\",\"guildId\":5,\"payload\":{\"channelId\":1,\"content\":\"hi\"}}");
        verify(router, timeout(2000)).route(eq(new AuthenticatedUser(9, "carol")), eq(CommandType.SEND_MESSAGE),
                eq("x"), eq(5L), any());

        client.send("{\"type\":\"LAUNCH_MISSILES\",\"nonce\":\"y\"}");
        JsonNode error = client.next();
        assertThat(error.get("type").asText()).isEqualTo("ERROR");
        assertThat(error.get("nonce").asText()).isEqualTo("y");
    }

    @Test
    void invalidTokenClosesTheConnection() throws Exception {
        KeyPair other = JwtKeys.generate();
        String forged = new JwtIssuer((RSAPrivateKey) other.getPrivate(), "discussit-auth", Duration.ofMinutes(5))
                .issue(new AuthenticatedUser(1, "mallory"));
        Client client = connect();

        client.send("{\"type\":\"IDENTIFY\",\"token\":\"" + forged + "\"}");

        assertThat(client.closed.get(5, TimeUnit.SECONDS).getCode()).isEqualTo(4001);
    }

    @Test
    void commandsBeforeIdentifyAreRejected() throws Exception {
        Client client = connect();

        client.send("{\"type\":\"SEND_MESSAGE\",\"guildId\":5}");

        assertThat(client.closed.get(5, TimeUnit.SECONDS).getCode()).isEqualTo(4001);
    }

    @Test
    void mediaSetupIsCorrelatedToOnlyTheRequestingConnection() throws Exception {
        when(registry.register(any())).thenReturn(List.of());
        when(rabbit.convertSendAndReceive(eq(Topology.MEDIA_INTERNAL_EXCHANGE), eq(Topology.MEDIA_COMMAND_KEY),
                any(MediaGatewayRequest.class)))
                .thenAnswer(invocation -> {
                    MediaGatewayRequest request = invocation.getArgument(2);
                    return new MediaGatewayResponse(request.requestId(), EventType.VOICE_SESSION,
                            mapper.createObjectNode().put("serverSetup", "one-connection-only"), null, null);
                });
        Client first = connect();
        Client second = connect();
        String identity = token(9, "carol");
        first.send("{\"type\":\"IDENTIFY\",\"token\":\"" + identity + "\"}");
        second.send("{\"type\":\"IDENTIFY\",\"token\":\"" + identity + "\"}");
        first.next();
        second.next();

        first.send("{\"type\":\"VOICE_CONNECT\",\"nonce\":\"v1\",\"payload\":{\"channelId\":5,\"userId\":99}}");

        JsonNode setup = first.next();
        assertThat(setup.get("type").asText()).isEqualTo("VOICE_SESSION");
        assertThat(setup.get("nonce").asText()).isEqualTo("v1");
        assertThat(setup.at("/payload/serverSetup").asText()).isEqualTo("one-connection-only");
        assertThat(second.messages.poll(200, TimeUnit.MILLISECONDS)).isNull();
        verify(router, org.mockito.Mockito.never()).route(any(), any(), any(), any(), any());
    }

    @Test
    void silentConnectionsTimeOut() throws Exception {
        Client client = connect();

        assertThat(client.closed.get(5, TimeUnit.SECONDS).getCode()).isEqualTo(4002);
    }

    private String token(long userId, String username) {
        return new JwtIssuer((RSAPrivateKey) KEYS.getPrivate(), "discussit-auth", Duration.ofMinutes(5))
                .issue(new AuthenticatedUser(userId, username));
    }

    private Client connect() throws Exception {
        Client client = new Client();
        client.session = new StandardWebSocketClient()
                .execute(client, "ws://localhost:" + port + "/ws").get(5, TimeUnit.SECONDS);
        return client;
    }

    private class Client extends TextWebSocketHandler {
        final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        final CompletableFuture<CloseStatus> closed = new CompletableFuture<>();
        WebSocketSession session;

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            messages.add(message.getPayload());
        }

        @Override
        public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
            closed.complete(status);
        }

        void send(String text) throws Exception {
            session.sendMessage(new TextMessage(text));
        }

        JsonNode next() throws Exception {
            String message = messages.poll(5, TimeUnit.SECONDS);
            assertThat(message).as("expected a message").isNotNull();
            return mapper.readTree(message);
        }
    }
}
