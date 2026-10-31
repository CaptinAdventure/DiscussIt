package com.discussit.media;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class StreamingCallbackServiceTest {
    private static final String SECRET = "test-callback-key";
    private MediaIntegrationStore store;
    private StreamingCallbackService callbacks;

    @BeforeEach
    void setUp() {
        store = mock(MediaIntegrationStore.class);
        StreamingServerProperties properties = new StreamingServerProperties(
                "https://media.example", "api-key-not-used", "wss://media.example",
                "tenant-1", "{\"active\":\"" + SECRET + "\"}", "203.0.113.0/24", "10.0.0.0/8",
                Duration.ofSeconds(3), Duration.ofSeconds(5));
        callbacks = new StreamingCallbackService(store, mock(StreamingServerClient.class),
                properties, new ObjectMapper().findAndRegisterModules(),
                mock(VoiceChannelAccess.class), mock(org.springframework.amqp.rabbit.core.RabbitTemplate.class));
    }

    @Test
    void verifiesExactSignedBodyAndPersistsReceiptBeforeResolvingRoom() throws Exception {
        UUID eventId = UUID.randomUUID();
        long timestamp = Instant.now().getEpochSecond();
        byte[] body = envelope(eventId);
        when(store.persistCallback(any(), any())).thenReturn(true);
        when(store.roomByExternalId("opaque-room")).thenReturn(Optional.empty());

        callbacks.receive(Long.toString(timestamp), eventId.toString(), "active",
                signature(timestamp, eventId, body), body);

        verify(store).persistCallback(argThat(pending -> pending.eventId().equals(eventId)
                && pending.roomVersion().intValueExact() == 1), any());
        verify(store).roomByExternalId("opaque-room");
    }

    @Test
    void rejectsBodyTamperingBeforePersistingReceipt() throws Exception {
        UUID eventId = UUID.randomUUID();
        long timestamp = Instant.now().getEpochSecond();
        byte[] signed = envelope(eventId);
        byte[] tampered = new String(signed, StandardCharsets.UTF_8)
                .replace("opaque-room", "other-room").getBytes(StandardCharsets.UTF_8);

        assertThrows(StreamingCallbackService.InvalidCallbackException.class,
                () -> callbacks.receive(Long.toString(timestamp), eventId.toString(), "active",
                        signature(timestamp, eventId, signed), tampered));

        verifyNoInteractions(store);
    }

    @Test
    void callbackSourcePolicyFailsClosedWithoutConfiguredAllowlist() {
        StreamingCallbackService unconfigured = service("", "");

        org.junit.jupiter.api.Assertions.assertFalse(unconfigured.sourceAllowed("203.0.113.10"));
        org.junit.jupiter.api.Assertions.assertFalse(
                unconfigured.sourceAllowed("10.2.0.3", java.util.List.of("203.0.113.10")));
    }

    @Test
    void callbackSourcePolicyUsesForwardedAddressOnlyThroughTrustedProxy() {
        org.junit.jupiter.api.Assertions.assertTrue(
                callbacks.sourceAllowed("10.2.0.3", java.util.List.of("203.0.113.10")));
        org.junit.jupiter.api.Assertions.assertFalse(
                callbacks.sourceAllowed("198.51.100.8", java.util.List.of("203.0.113.10")));
        org.junit.jupiter.api.Assertions.assertFalse(callbacks.sourceAllowed("10.2.0.3"));
        org.junit.jupiter.api.Assertions.assertTrue(
                callbacks.sourceAllowed("10.2.0.3", java.util.List.of("198.51.100.8, 203.0.113.10")));
    }

    @Test
    void callbackSourcePolicyWalksTrustedProxyChainFromNearestPeer() {
        StreamingCallbackService chained = service("203.0.113.0/24", "10.0.0.0/8");

        org.junit.jupiter.api.Assertions.assertTrue(chained.sourceAllowed("10.2.0.3",
                java.util.List.of("203.0.113.10, 10.1.0.5")));
        org.junit.jupiter.api.Assertions.assertFalse(chained.sourceAllowed("10.2.0.3",
                java.util.List.of("203.0.113.10, 198.51.100.8")));
    }

    @Test
    void callbackControllerAcceptsAllowlistedForwardedSourceFromTrustedProxy() throws Exception {
        UUID eventId = UUID.randomUUID();
        long timestamp = Instant.now().getEpochSecond();
        byte[] body = envelope(eventId);
        when(store.persistCallback(any(), any())).thenReturn(true);
        when(store.roomByExternalId("opaque-room")).thenReturn(Optional.empty());
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("10.2.0.3");
        request.addHeader("X-Forwarded-For", "203.0.113.10");

        var response = new StreamingCallbackController(callbacks).callback(Long.toString(timestamp),
                eventId.toString(), "active", signature(timestamp, eventId, body), body, request);

        org.junit.jupiter.api.Assertions.assertEquals(HttpStatus.NO_CONTENT, response.getStatusCode());
        verify(store).persistCallback(any(), any());
    }

    @Test
    void callbackControllerIgnoresSpoofedForwardedSourceFromUntrustedPeer() throws Exception {
        UUID eventId = UUID.randomUUID();
        long timestamp = Instant.now().getEpochSecond();
        byte[] body = envelope(eventId);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("198.51.100.8");
        request.addHeader("X-Forwarded-For", "203.0.113.10");

        var response = new StreamingCallbackController(callbacks).callback(Long.toString(timestamp),
                eventId.toString(), "active", signature(timestamp, eventId, body), body, request);

        org.junit.jupiter.api.Assertions.assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        verifyNoInteractions(store);
    }

    private StreamingCallbackService service(String callbackCidrs, String trustedProxyCidrs) {
        StreamingServerProperties properties = new StreamingServerProperties(
                "https://media.example", "api-key-not-used", "wss://media.example",
                "tenant-1", "{\"active\":\"" + SECRET + "\"}", callbackCidrs, trustedProxyCidrs,
                Duration.ofSeconds(3), Duration.ofSeconds(5));
        return new StreamingCallbackService(store, mock(StreamingServerClient.class), properties,
                new ObjectMapper().findAndRegisterModules(), mock(VoiceChannelAccess.class),
                mock(org.springframework.amqp.rabbit.core.RabbitTemplate.class));
    }

    private static byte[] envelope(UUID eventId) {
        return ("{\"schemaVersion\":2,\"eventId\":\"" + eventId + "\","
                + "\"eventType\":\"room.created\",\"tenantId\":\"tenant-1\","
                + "\"roomId\":\"opaque-room\",\"roomEpoch\":\"epoch-1\","
                + "\"occurredAt\":\"" + Instant.now() + "\",\"roomVersion\":\"1\","
                + "\"state\":\"ACTIVE\",\"changes\":[]}")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static String signature(long timestamp, UUID eventId, byte[] body) throws Exception {
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] prefix = ("v1\n" + timestamp + "\n" + eventId + "\n").getBytes(StandardCharsets.UTF_8);
        mac.update(prefix);
        mac.update(body);
        return "v1=" + HexFormat.of().formatHex(mac.doFinal());
    }
}
