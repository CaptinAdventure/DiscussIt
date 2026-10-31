package com.discussit.media;

import com.discussit.common.messaging.EventType;
import com.discussit.common.messaging.MediaGatewayRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static com.discussit.media.StreamingApiModels.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MediaCommandHandlerTest {
    private VoiceChannelAccess access;
    private MediaIntegrationStore store;
    private StreamingServerClient streaming;
    private MediaCommandHandler handler;
    private MediaIntegrationStore.Room room;
    private MediaIntegrationStore.Session session;
    private final Instant expiry = Instant.now().plusSeconds(30);
    private final UUID localId = UUID.randomUUID();
    private final UUID provisionOperation = UUID.randomUUID();
    private String participantId;
    private final String connectionId = "gateway-connection";

    @BeforeEach
    void setUp() {
        access = mock(VoiceChannelAccess.class);
        store = mock(MediaIntegrationStore.class);
        streaming = mock(StreamingServerClient.class);
        room = new MediaIntegrationStore.Room(5, "opaque-room", "epoch-1", BigInteger.ZERO,
                "ACTIVE", UUID.randomUUID(), null);
        session = session("PROVISIONING", "PROVISIONING", BigInteger.ZERO);
        when(access.find(5)).thenReturn(Optional.of(new VoiceChannelAccess.VoiceChannel(
                5, 1, 10, true, List.of(10L), List.of())));
        when(store.activeForConnection(5, 10, connectionId)).thenReturn(Optional.empty());
        when(store.ensureRoomMapping(eq(5L), any())).thenReturn(room);
        when(store.roomByChannel(5)).thenReturn(Optional.of(room));
        when(store.createOrLoadSession(eq(5L), eq(10L), eq(connectionId), anyString(), anyString(),
                anyBoolean(), anyBoolean(), any())).thenAnswer(invocation -> {
            participantId = invocation.getArgument(3);
            session = session("PROVISIONING", "PROVISIONING", BigInteger.ZERO);
            return session;
        });
        handler = new MediaCommandHandler(access, store, streaming,
                new StreamingServerProperties("https://api.example", "server-key", "wss://media.example",
                        "tenant", "{}", "", "", null, null), new ObjectMapper().findAndRegisterModules(),
                mock(RabbitTemplate.class));
    }

    @Test
    void initialProvisionReturnsSetupOnlyWithGenerationOne() {
        ClientConnection setup = setup();
        when(streaming.provision(anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(invocation -> participant("PROVISIONED", "1", setup));
        when(store.sessionProvisioned(eq(localId), eq("epoch-1"), eq("server-session"), eq("PROVISIONED"),
                eq("1"), eq("1"), eq("1"), eq(expiry), any())).thenReturn(true);

        var response = handler.handle(connectRequest());

        verify(store).sessionProvisioned(any(), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), any(), any());
        assertThat(response.eventType()).withFailMessage("code=%s message=%s",
                response.errorCode(), response.errorMessage()).isEqualTo(EventType.VOICE_SESSION);
        assertThat(response.payload().path("credentialGeneration").asText()).isEqualTo("1");
        assertThat(response.payload().path("clientConnection").path("signalingUrl").asText())
                .isEqualTo(setup.signalingUrl());
        verify(store).sessionProvisioned(eq(localId), eq("epoch-1"), eq("server-session"), eq("PROVISIONED"),
                eq("1"), eq("1"), eq("1"), eq(expiry), any());
    }

    @Test
    void setupWithoutItsGenerationIsDiscardedAndReportedUnavailable() {
        when(streaming.provision(anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(invocation -> participant("PROVISIONED", null, setup()));
        when(store.sessionProvisioned(eq(localId), eq("epoch-1"), eq("server-session"), eq("PROVISIONED"),
                eq("1"), isNull(), eq("1"), eq(expiry), any())).thenReturn(true);
        when(streaming.roster(anyString(), isNull(), isNull())).thenReturn(roster("PROVISIONED"));

        var response = handler.handle(connectRequest());

        assertThat(response.eventType()).isEqualTo(EventType.ERROR);
        assertThat(response.errorCode()).isEqualTo("UNAVAILABLE");
        verify(streaming, never()).issueCredentials(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void metadataOnlyProvisionReplayRequiresFreshCredentialIssuance() {
        when(streaming.provision(anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(invocation -> participant("PROVISIONED", null, null));
        when(store.sessionProvisioned(eq(localId), eq("epoch-1"), eq("server-session"), eq("PROVISIONED"),
                eq("1"), isNull(), eq("1"), eq(expiry), any())).thenReturn(true);
        when(streaming.roster(anyString(), isNull(), isNull())).thenReturn(roster("PROVISIONED"));
        AtomicInteger lookup = new AtomicInteger();
        when(store.sessionById(localId)).thenAnswer(invocation -> Optional.of(session("PROVISIONED",
                "PROVISIONED", lookup.incrementAndGet() == 1 ? BigInteger.ONE : BigInteger.TWO)));
        when(store.credentialOperation(eq(localId), any(), any())).thenReturn(true);
        when(store.credentialIssued(eq(localId), any(), eq("2"), any())).thenReturn(true);
        ClientConnection setup = setup();
        when(streaming.issueCredentials(anyString(), anyString(), anyString(), eq("server-session"), anyString()))
                .thenAnswer(invocation -> new CredentialIssue(participantId, "server-session", "epoch-1",
                        "PROVISIONED", new Capabilities(true, true, true), "1", "1", expiry, "2", true, setup));

        var response = handler.handle(connectRequest());

        verify(streaming).issueCredentials(anyString(), anyString(), anyString(), eq("server-session"), anyString());
        assertThat(response.eventType()).withFailMessage("code=%s message=%s",
                response.errorCode(), response.errorMessage()).isEqualTo(EventType.VOICE_SESSION);
        assertThat(response.payload().path("credentialGeneration").asText()).isEqualTo("2");
        assertThat(response.payload().path("clientConnection").isObject()).isTrue();
        verify(streaming).issueCredentials(anyString(), anyString(), eq(participantId), eq("server-session"), anyString());
    }

    @Test
    void joinedProvisionReplayReturnsStatusWithoutRequestingCredentials() {
        when(streaming.provision(anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(invocation -> participant("JOINED", null, null));
        when(store.sessionProvisioned(eq(localId), eq("epoch-1"), eq("server-session"), eq("JOINED"),
                eq("1"), isNull(), eq("1"), eq(expiry), any())).thenReturn(true);
        when(streaming.roster(anyString(), isNull(), isNull())).thenReturn(roster("JOINED"));
        when(store.sessionById(localId)).thenAnswer(invocation ->
                Optional.of(session("PROVISIONED", "JOINED", BigInteger.ONE)));

        var response = handler.handle(connectRequest());

        assertThat(response.eventType()).isEqualTo(EventType.VOICE_SESSION);
        assertThat(response.payload().path("state").asText()).isEqualTo("JOINED");
        assertThat(response.payload().has("clientConnection")).isFalse();
        assertThat(response.payload().has("credentialGeneration")).isFalse();
        verify(streaming, never()).issueCredentials(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void leaveRaceWithAlreadyEndedSessionReturnsTerminalState() {
        when(store.activeForConnection(5, 10, connectionId))
                .thenReturn(Optional.of(session("PROVISIONED", "PROVISIONED", BigInteger.ONE)));
        when(store.requestTermination(eq(localId), any())).thenReturn(null);
        when(store.sessionById(localId))
                .thenReturn(Optional.of(session("ENDED", "ENDED", BigInteger.ONE)));

        var response = handler.handle(new MediaGatewayRequest("leave-1",
                MediaGatewayRequest.Operation.LEAVE, 10, connectionId, 5, null));

        assertThat(response.eventType()).isEqualTo(EventType.VOICE_SESSION);
        assertThat(response.payload().path("state").asText()).isEqualTo("ENDED");
        verify(streaming, never()).terminateParticipant(anyString(), anyString(), anyString(), anyString(),
                anyString());
    }

    private MediaGatewayRequest connectRequest() {
        return new MediaGatewayRequest("request-1", MediaGatewayRequest.Operation.CONNECT,
                10, connectionId, 5, null);
    }

    private Participant participant(String state, String generation, ClientConnection setup) {
        return new Participant(participantId, "server-session", "epoch-1", state,
                new Capabilities(true, true, true), "1", "1", expiry, generation, setup);
    }

    private Roster roster(String state) {
        return new Roster("opaque-room", "epoch-1", "ACTIVE", "1",
                List.of(new RosterParticipant(participantId, "server-session", state,
                        new Capabilities(true, true, true), "1", "1", expiry, expiry, List.of())));
    }

    private ClientConnection setup() {
        return new ClientConnection("wss://media.example/signaling?authorization=single-use",
                Instant.now().plusSeconds(30));
    }

    private MediaIntegrationStore.Session session(String desiredState, String observedState,
                                                  BigInteger credentialGeneration) {
        return new MediaIntegrationStore.Session(localId, 5, 10, connectionId, participantId,
                "server-session", "epoch-1", desiredState, observedState,
                true, true, true, true, BigInteger.ONE, credentialGeneration, BigInteger.ONE,
                BigInteger.ONE, expiry, 1, "resume-hash", provisionOperation, null, null, null);
    }
}
