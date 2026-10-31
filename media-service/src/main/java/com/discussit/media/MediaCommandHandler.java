package com.discussit.media;

import com.discussit.common.acl.Permission;
import com.discussit.common.messaging.EventType;
import com.discussit.common.messaging.MediaGatewayRequest;
import com.discussit.common.messaging.MediaGatewayResponse;
import com.discussit.common.messaging.Topology;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.discussit.media.StreamingApiModels.*;

@Component
public class MediaCommandHandler {
    private final VoiceChannelAccess access;
    private final MediaIntegrationStore store;
    private final StreamingServerClient streaming;
    private final StreamingServerProperties properties;
    private final ObjectMapper mapper;
    private final RabbitTemplate rabbit;
    private final Clock clock = Clock.systemUTC();
    private final SecureRandom random = new SecureRandom();

    public MediaCommandHandler(VoiceChannelAccess access, MediaIntegrationStore store,
                              StreamingServerClient streaming, StreamingServerProperties properties,
                              ObjectMapper mapper, RabbitTemplate rabbit) {
        this.access = access;
        this.store = store;
        this.streaming = streaming;
        this.properties = properties;
        this.mapper = mapper;
        this.rabbit = rabbit;
    }

    @RabbitListener(queues = Topology.MEDIA_COMMAND_QUEUE)
    public MediaGatewayResponse handle(MediaGatewayRequest request) {
        if (request == null || request.operation() == null || request.requestId() == null
                || request.connectionId() == null || request.userId() <= 0 || request.channelId() <= 0) {
            return MediaGatewayResponse.error(request == null ? null : request.requestId(),
                    "INVALID", "Invalid voice request");
        }
        try {
            return switch (request.operation()) {
                case CONNECT -> connect(request);
                case RESUME -> resume(request);
                case LEAVE -> leave(request);
                case FETCH_ROSTER -> fetchRoster(request);
                case ABANDON -> abandon(request);
            };
        } catch (StreamingServerClient.StreamingApiException e) {
            return MediaGatewayResponse.error(request.requestId(), e.code(), safeMessage(e.code()));
        } catch (RuntimeException e) {
            return MediaGatewayResponse.error(request.requestId(), "UNAVAILABLE",
                    "Voice service temporarily unavailable");
        }
    }

    private MediaGatewayResponse connect(MediaGatewayRequest request) {
        VoiceChannelAccess.VoiceChannel channel = authorizedChannel(request.channelId(), request.userId(), true);
        var permissions = channel.permissions(request.userId());
        if (!permissions.contains(Permission.CONNECT_VOICE)) {
            throw apiFailure("FORBIDDEN");
        }
        var existing = store.activeForConnection(channel.channelId(), request.userId(), request.connectionId());
        if (existing.isPresent()) return connectExisting(request, channel, existing.get());
        MediaIntegrationStore.Room room = ensureRoom(channel.channelId());
        String resumeHandle = randomHandle();
        String participantId = UUID.randomUUID().toString();
        MediaIntegrationStore.Session session = store.createOrLoadSession(channel.channelId(), request.userId(),
                request.connectionId(), participantId, digest(resumeHandle),
                permissions.contains(Permission.SPEAK), permissions.contains(Permission.VIDEO), clock.instant());
        if (!request.connectionId().equals(session.connectionId()) || !participantId.equals(session.participantId())) {
            throw apiFailure("VOICE_SESSION_CONFLICT");
        }

        Capabilities capabilities = new Capabilities(true, session.publishAudio(), session.publishVideo());
        Participant provision;
        try {
            provision = streaming.provision(room.roomId(), room.roomEpoch(),
                    session.provisionOperationId().toString(), session.participantId(), capabilities);
        } catch (RuntimeException e) {
            store.operationRetry(session.provisionOperationId(), clock.instant().plusSeconds(2));
            throw e;
        }
        if (!validProvisionMetadata(provision, room, session)) {
            store.operationRetry(session.provisionOperationId(), clock.instant().plusSeconds(2));
            refreshSnapshot(room, channel.channelId());
            throw apiFailure("UNAVAILABLE");
        }
        boolean hasSetup = provision.clientConnection() != null;
        boolean hasGeneration = provision.credentialGeneration() != null;
        if (hasSetup != hasGeneration || (hasSetup && !"1".equals(provision.credentialGeneration()))) {
            store.operationRetry(session.provisionOperationId(), clock.instant().plusSeconds(2));
            store.sessionProvisioned(session.localId(), room.roomEpoch(), provision.sessionId(), provision.state(),
                    provision.capabilityVersion(), null, provision.leaseGeneration(),
                    provision.leaseExpiresAt(), clock.instant());
            refreshSnapshot(room, channel.channelId());
            throw apiFailure("UNAVAILABLE");
        }
        boolean accepted = store.sessionProvisioned(session.localId(), room.roomEpoch(), provision.sessionId(),
                provision.state(), provision.capabilityVersion(), provision.credentialGeneration(),
                provision.leaseGeneration(),
                provision.leaseExpiresAt(), clock.instant());
        if (!accepted) {
            store.retainProvisionedSessionForTermination(session.localId(), room.roomEpoch(), provision.sessionId(),
                    clock.instant());
            MediaIntegrationStore.Session ending = store.sessionById(session.localId()).orElse(session);
            UUID termination = store.requestTermination(session.localId(), clock.instant());
            terminate(ending, termination);
            throw apiFailure("VOICE_SESSION_CONFLICT");
        }
        if (hasSetup) {
            validateConnection(provision.clientConnection());
            return sessionReply(request, channel, room, session, provision.state(), provision.clientConnection(),
                    provision.credentialGeneration(), resumeHandle, provision.leaseGeneration(),
                    provision.leaseExpiresAt());
        }
        if (!refreshSnapshot(room, channel.channelId())) throw apiFailure("UNAVAILABLE");
        MediaIntegrationStore.Session refreshed = store.sessionById(session.localId())
                .orElseThrow(() -> apiFailure("UNAVAILABLE"));
        if ("JOINED".equals(refreshed.observedState())) {
            return sessionReply(request, channel, room, refreshed, refreshed.observedState(), null,
                    null, resumeHandle, refreshed.leaseGeneration().toString(), refreshed.leaseExpiresAt());
        }
        if (!"PROVISIONED".equals(refreshed.observedState())
                && !"RECONNECTING".equals(refreshed.observedState())) {
            throw apiFailure("UNAVAILABLE");
        }
        CredentialIssue issued = issueCredentials(room, refreshed);
        validateConnection(issued.clientConnection());
        return sessionReply(request, channel, room, refreshed, issued.state(), issued.clientConnection(),
                issued.credentialGeneration(), resumeHandle, issued.leaseGeneration(), issued.leaseExpiresAt());
    }

    private MediaGatewayResponse connectExisting(MediaGatewayRequest request,
                                                 VoiceChannelAccess.VoiceChannel channel,
                                                 MediaIntegrationStore.Session session) {
        if ("END_REQUESTED".equals(session.desiredState()) || "ENDED".equals(session.desiredState())) {
            throw apiFailure("VOICE_SESSION_CONFLICT");
        }
        String resumeHandle = randomHandle();
        MediaIntegrationStore.Room room = ensureRoom(channel.channelId());
        if ("PROVISIONING".equals(session.desiredState())) {
            Participant provision;
            try {
                provision = streaming.provision(room.roomId(), room.roomEpoch(),
                        session.provisionOperationId().toString(), session.participantId(),
                        new Capabilities(true, session.publishAudio(), session.publishVideo()));
            } catch (RuntimeException e) {
                store.operationRetry(session.provisionOperationId(), clock.instant().plusSeconds(2));
                throw e;
            }
            if (!validProvisionMetadata(provision, room, session)) {
                store.operationRetry(session.provisionOperationId(), clock.instant().plusSeconds(2));
                refreshSnapshot(room, channel.channelId());
                throw apiFailure("UNAVAILABLE");
            }
            boolean hasSetup = provision.clientConnection() != null;
            boolean hasGeneration = provision.credentialGeneration() != null;
            if (hasSetup != hasGeneration || (hasSetup && !"1".equals(provision.credentialGeneration()))) {
                store.sessionProvisioned(session.localId(), room.roomEpoch(), provision.sessionId(),
                        provision.state(), provision.capabilityVersion(), null, provision.leaseGeneration(),
                        provision.leaseExpiresAt(), clock.instant());
                refreshSnapshot(room, channel.channelId());
                throw apiFailure("UNAVAILABLE");
            }
            if (!store.sessionProvisioned(session.localId(), room.roomEpoch(), provision.sessionId(),
                    provision.state(), provision.capabilityVersion(), provision.credentialGeneration(),
                    provision.leaseGeneration(), provision.leaseExpiresAt(), clock.instant())) {
                store.retainProvisionedSessionForTermination(session.localId(), room.roomEpoch(),
                        provision.sessionId(), clock.instant());
                UUID termination = store.requestTermination(session.localId(), clock.instant());
                terminate(store.sessionById(session.localId()).orElse(session), termination);
                throw apiFailure("VOICE_SESSION_CONFLICT");
            }
            if (hasSetup) {
                validateConnection(provision.clientConnection());
                return connectExistingReply(request, channel, room, session, provision.state(),
                        provision.clientConnection(), provision.credentialGeneration(), resumeHandle,
                        provision.leaseGeneration(), provision.leaseExpiresAt());
            }
        }
        if (!refreshSnapshot(room, channel.channelId())) throw apiFailure("UNAVAILABLE");
        MediaIntegrationStore.Session refreshed = store.sessionById(session.localId())
                .orElseThrow(() -> apiFailure("VOICE_SESSION_EXPIRED"));
        if ("JOINED".equals(refreshed.observedState())) {
            return connectExistingReply(request, channel, room, refreshed, "JOINED", null, null, resumeHandle,
                    refreshed.leaseGeneration().toString(), refreshed.leaseExpiresAt());
        }
        if (!canRemainConnected(channel, refreshed)
                || !("PROVISIONED".equals(refreshed.observedState())
                || "RECONNECTING".equals(refreshed.observedState()))) {
            throw apiFailure("VOICE_SESSION_EXPIRED");
        }
        CredentialIssue issued = issueCredentials(room, refreshed);
        validateConnection(issued.clientConnection());
        return connectExistingReply(request, channel, room, refreshed, issued.state(), issued.clientConnection(),
                issued.credentialGeneration(), resumeHandle, issued.leaseGeneration(), issued.leaseExpiresAt());
    }

    private MediaGatewayResponse connectExistingReply(MediaGatewayRequest request,
                                                       VoiceChannelAccess.VoiceChannel channel,
                                                       MediaIntegrationStore.Room room,
                                                       MediaIntegrationStore.Session session, String lifecycle,
                                                       ClientConnection connection, String generation,
                                                       String resumeHandle, String leaseGeneration,
                                                       Instant leaseExpiresAt) {
        String oldHash = session.resumeHandleHash();
        long reboundGeneration = session.operationGeneration() + 1;
        if (!store.rotateResumeHandle(session.localId(), request.userId(), oldHash, digest(resumeHandle),
                request.connectionId(), clock.instant())) {
            throw apiFailure("VOICE_SESSION_CONFLICT");
        }
        try {
            return sessionReply(request, channel, room, session, lifecycle, connection, generation,
                    resumeHandle, leaseGeneration, leaseExpiresAt);
        } catch (RuntimeException e) {
            store.restoreResumeHandle(session.localId(), request.userId(), digest(resumeHandle), oldHash,
                    request.connectionId(), session.connectionId(), reboundGeneration, clock.instant());
            throw e;
        }
    }

    private MediaGatewayResponse resume(MediaGatewayRequest request) {
        if (request.resumeHandle() == null || request.resumeHandle().isBlank()) {
            throw apiFailure("VOICE_SESSION_EXPIRED");
        }
        VoiceChannelAccess.VoiceChannel channel = authorizedChannel(request.channelId(), request.userId(), true);
        if (!channel.permissions(request.userId()).contains(Permission.CONNECT_VOICE)) {
            throw apiFailure("FORBIDDEN");
        }
        String oldHash = digest(request.resumeHandle());
        MediaIntegrationStore.Session session = store.sessionsForOwner(channel.channelId(), request.userId()).stream()
                .filter(s -> MessageDigest.isEqual(
                        s.resumeHandleHash().getBytes(StandardCharsets.US_ASCII),
                        oldHash.getBytes(StandardCharsets.US_ASCII)))
                .findFirst().orElseThrow(() -> apiFailure("VOICE_SESSION_EXPIRED"));
        String newHandle = randomHandle();
        if (!store.rotateResumeHandle(session.localId(), request.userId(), oldHash, digest(newHandle),
                request.connectionId(), clock.instant())) {
            throw apiFailure("VOICE_SESSION_EXPIRED");
        }
        long reboundGeneration = session.operationGeneration() + 1;
        try {
            MediaIntegrationStore.Room room = store.roomByChannel(channel.channelId())
                    .orElseThrow(() -> apiFailure("VOICE_SESSION_EXPIRED"));
            Roster roster = streaming.roster(room.roomId(), null, null);
            store.applyRosterState(channel.channelId(), roster.roomEpoch(),
                    new java.math.BigInteger(roster.snapshotVersion()), roster.state(),
                    roster.participants().stream().map(p -> new MediaIntegrationStore.RosterState(
                            p.participantId(), p.state(), p.capabilityVersion(), p.leaseGeneration(),
                            p.leaseExpiresAt(), p.capabilities().publishAudio(), p.capabilities().publishVideo(),
                            mediaSources(p.media())
                    )).toList(), clock.instant());
            MediaIntegrationStore.Session refreshed = store.sessionById(session.localId())
                    .orElseThrow(() -> apiFailure("VOICE_SESSION_EXPIRED"));
            if ("JOINED".equals(refreshed.observedState())) {
                return sessionReply(request, channel, room, refreshed, refreshed.observedState(), null,
                        null, newHandle, refreshed.leaseGeneration().toString(), refreshed.leaseExpiresAt());
            }
            if (!"PROVISIONED".equals(refreshed.observedState())
                    && !"RECONNECTING".equals(refreshed.observedState())) {
                throw apiFailure("VOICE_SESSION_EXPIRED");
            }
            if (!canRemainConnected(channel, refreshed)) throw apiFailure("VOICE_SESSION_EXPIRED");
            CredentialIssue issue = issueCredentials(room, refreshed);
            validateConnection(issue.clientConnection());
            return sessionReply(request, channel, room, refreshed, issue.state(), issue.clientConnection(),
                    issue.credentialGeneration(), newHandle, issue.leaseGeneration(), issue.leaseExpiresAt());
        } catch (RuntimeException e) {
            store.restoreResumeHandle(session.localId(), request.userId(), digest(newHandle), oldHash,
                    request.connectionId(), session.connectionId(), reboundGeneration, clock.instant());
            throw e;
        }
    }

    private MediaGatewayResponse leave(MediaGatewayRequest request) {
        var session = store.activeForConnection(request.channelId(), request.userId(), request.connectionId());
        if (session.isEmpty()) {
            return response(request, EventType.VOICE_SESSION, Map.of(
                    "channelId", request.channelId(), "state", "ENDED"));
        }
        UUID operationId = store.requestTermination(session.get().localId(), clock.instant());
        boolean completed = terminate(session.get(), operationId);
        return response(request, EventType.VOICE_SESSION, Map.of(
                "channelId", request.channelId(), "voiceSessionId", session.get().localId().toString(),
                "state", completed ? "ENDED" : "END_REQUESTED"));
    }

    private MediaGatewayResponse abandon(MediaGatewayRequest request) {
        var session = store.activeForConnection(request.channelId(), request.userId(), request.connectionId());
        session.ifPresent(value -> {
            UUID operationId = store.requestTermination(value.localId(), clock.instant());
            terminate(value, operationId);
        });
        return response(request, EventType.VOICE_SESSION, Map.of("channelId", request.channelId(), "state", "ENDED"));
    }

    private MediaGatewayResponse fetchRoster(MediaGatewayRequest request) {
        VoiceChannelAccess.VoiceChannel channel = authorizedChannel(request.channelId(), request.userId(), false);
        MediaIntegrationStore.Room room = store.roomByChannel(channel.channelId()).orElse(null);
        if (room == null || room.roomEpoch() == null) {
            return response(request, EventType.VOICE_ROSTER, Map.of("channelId", channel.channelId(),
                    "roomState", "PROVISIONING", "roomVersion", "0", "participants", List.of()));
        }
        Roster roster = streaming.roster(room.roomId(), null, null);
        store.applyRosterState(channel.channelId(), roster.roomEpoch(), new java.math.BigInteger(roster.snapshotVersion()),
                roster.state(), roster.participants().stream().map(p -> new MediaIntegrationStore.RosterState(
                        p.participantId(), p.state(), p.capabilityVersion(), p.leaseGeneration(), p.leaseExpiresAt(),
                        p.capabilities().publishAudio(), p.capabilities().publishVideo(), mediaSources(p.media())
                )).toList(), clock.instant());
        List<Map<String, Object>> participants = new ArrayList<>();
        for (RosterParticipant remote : roster.participants()) {
            store.sessionByParticipant(channel.channelId(), remote.participantId(), roster.roomEpoch())
                    .filter(s -> channel.members().contains(s.userId())
                            && channel.permissions(s.userId()).contains(Permission.VIEW_CHANNEL))
                    .ifPresent(s -> {
                        Map<String, Object> participant = new LinkedHashMap<>();
                        participant.put("userId", s.userId());
                        participant.put("voiceSessionId", s.localId().toString());
                        participant.put("state", remote.state());
                        participant.put("canSpeak", remote.capabilities().publishAudio());
                        participant.put("canVideo", remote.capabilities().publishVideo());
                        participant.put("media", remote.media() == null ? List.of() : remote.media().stream()
                                .map(m -> {
                                    Map<String, Object> source = new LinkedHashMap<>();
                                    source.put("sourceId", m.sourceId());
                                    source.put("sourceKind", m.sourceKind());
                                    source.put("streamId", m.streamId());
                                    source.put("mediaKind", m.mediaKind());
                                    source.put("state", m.state());
                                    return source;
                                }).toList());
                        participants.add(participant);
                    });
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("channelId", channel.channelId());
        body.put("roomEpoch", roster.roomEpoch());
        body.put("roomState", roster.state());
        body.put("roomVersion", roster.snapshotVersion());
        body.put("participants", participants);
        return response(request, EventType.VOICE_ROSTER, body);
    }

    private MediaIntegrationStore.Room ensureRoom(long channelId) {
        MediaIntegrationStore.Room room = store.ensureRoomMapping(channelId, clock.instant());
        if (room.roomEpoch() != null && "ACTIVE".equals(room.state())) return room;
        RoomEnsure ensured = streaming.ensureRoom(room.roomId(), null, room.ensureOperationId().toString());
        if (ensured.roomEpoch() == null || ensured.snapshotVersion() == null) throw apiFailure("UNAVAILABLE");
        store.roomEnsured(channelId, ensured.roomEpoch(), new java.math.BigInteger(ensured.snapshotVersion()),
                clock.instant());
        return store.roomByChannel(channelId).orElseThrow();
    }

    private CredentialIssue issueCredentials(MediaIntegrationStore.Room room, MediaIntegrationStore.Session session) {
        for (int issueAttempt = 0; issueAttempt < 2; issueAttempt++) {
            MediaIntegrationStore.CredentialOperation pending =
                    store.currentCredentialOperation(session.localId()).orElse(null);
            UUID operationId;
            if (pending != null) {
                if (pending.nextAttemptAt().isAfter(clock.instant())) throw apiFailure("UNAVAILABLE");
                operationId = pending.operationId();
            } else {
                operationId = UUID.randomUUID();
                if (!store.credentialOperation(session.localId(), operationId, clock.instant())) {
                    throw apiFailure("VOICE_SESSION_EXPIRED");
                }
            }
            CredentialIssue issue = streaming.issueCredentials(room.roomId(), room.roomEpoch(), session.participantId(),
                    session.mediaSessionId(), operationId.toString());
            if (!validCredentialMetadata(issue, room, session)) throw apiFailure("UNAVAILABLE");
            if (issue.credentialAvailable()
                    && new java.math.BigInteger(issue.credentialGeneration())
                    .compareTo(session.credentialGeneration()) <= 0) {
                throw apiFailure("UNAVAILABLE");
            }

            if (!store.credentialIssued(session.localId(), operationId, issue.credentialGeneration(), clock.instant())) {
                throw apiFailure("UNAVAILABLE");
            }
            if (issue.credentialAvailable()) {
                MediaIntegrationStore.Session current = store.sessionById(session.localId()).orElseThrow();
                if (issue.clientConnection() == null
                        || new java.math.BigInteger(issue.credentialGeneration())
                        .compareTo(current.credentialGeneration()) != 0) {
                    throw apiFailure("UNAVAILABLE");
                }
                return issue;
            }
        }
        throw apiFailure("UNAVAILABLE");
    }

    @Scheduled(fixedDelay = 1_000, initialDelay = 1_000)
    public void recoverCredentialOperations() {
        Instant now = clock.instant();
        for (MediaIntegrationStore.CredentialOperation operation : store.credentialOperationsDue(now)) {
            MediaIntegrationStore.Session session = operation.session();
            VoiceChannelAccess.VoiceChannel channel = access.find(session.channelId()).orElse(null);
            if (!canRemainConnected(channel, session)
                    || !channel.permissions(session.userId()).contains(Permission.CONNECT_VOICE)) {
                store.credentialOperationCancelled(operation.operationId(), now);
                UUID termination = store.requestTermination(session.localId(), now);
                terminate(session, termination);
                continue;
            }
            MediaIntegrationStore.Room room = store.roomByChannel(session.channelId()).orElse(null);
            if (room == null || !room.roomEpoch().equals(session.roomEpoch())
                    || session.mediaSessionId() == null) {
                store.operationRetry(operation.operationId(), now.plusSeconds(2));
                continue;
            }
            try {
                CredentialIssue issue = streaming.issueCredentials(room.roomId(), room.roomEpoch(),
                        session.participantId(), session.mediaSessionId(), operation.operationId().toString());
                if (!validCredentialMetadata(issue, room, session)
                        || new java.math.BigInteger(issue.credentialGeneration())
                        .compareTo(session.credentialGeneration()) < 0
                        || !store.credentialIssued(session.localId(), operation.operationId(),
                        issue.credentialGeneration(), now)) {
                    store.operationRetry(operation.operationId(), now.plusSeconds(2));
                }
            } catch (RuntimeException e) {
                store.operationRetry(operation.operationId(), now.plusSeconds(2));
            }
        }
    }

    private boolean terminate(MediaIntegrationStore.Session session, UUID operationId) {
        if ("ENDED".equals(session.desiredState())) return true;
        if (operationId == null) {
            return store.sessionById(session.localId())
                    .map(current -> "ENDED".equals(current.desiredState())).orElse(false);
        }
        if (session.roomEpoch() == null || session.mediaSessionId() == null) {
            store.operationRetry(operationId, clock.instant().plusSeconds(2));
            return false;
        }
        MediaIntegrationStore.Room room = store.roomByChannel(session.channelId()).orElse(null);
        if (room == null) return false;
        try {
            streaming.terminateParticipant(room.roomId(), session.roomEpoch(), session.participantId(),
                    session.mediaSessionId(), operationId.toString());
            store.terminationCompleted(session.localId(), clock.instant());
            return true;
        } catch (StreamingServerClient.StreamingApiException e) {
            if ("VOICE_SESSION_EXPIRED".equals(e.code())) {
                store.terminationCompleted(session.localId(), clock.instant());
                return true;
            }
            store.operationRetry(operationId, clock.instant().plusSeconds(2));
            return false;
        } catch (RuntimeException e) {
            store.operationRetry(operationId, clock.instant().plusSeconds(2));
            return false;
        }
    }

    @Scheduled(fixedDelay = 2_000, initialDelay = 2_000)
    public void recoverPendingProvisions() {
        for (MediaIntegrationStore.Session session : store.provisioningOperationsDue(clock.instant())) {
            MediaIntegrationStore.Room room = store.roomByChannel(session.channelId()).orElse(null);
            if (room == null || session.roomEpoch() == null) {
                store.operationRetry(session.provisionOperationId(), clock.instant().plusSeconds(2));
                continue;
            }
            try {
                Participant provision = streaming.provision(room.roomId(), session.roomEpoch(),
                        session.provisionOperationId().toString(), session.participantId(),
                        new Capabilities(true, session.publishAudio(), session.publishVideo()));
                if (!validProvisionMetadata(provision, room, session)) {
                    store.operationRetry(session.provisionOperationId(), clock.instant().plusSeconds(2));
                    continue;
                }
                boolean paired = provision.clientConnection() != null
                        && "1".equals(provision.credentialGeneration());
                if (provision.clientConnection() != null
                        && (!paired || !unsignedDecimal(provision.credentialGeneration()))) {
                    refreshSnapshot(room, session.channelId());
                }
                if (store.sessionProvisioned(session.localId(), session.roomEpoch(), provision.sessionId(),
                        provision.state(), provision.capabilityVersion(),
                        paired ? provision.credentialGeneration() : null, provision.leaseGeneration(),
                        provision.leaseExpiresAt(), clock.instant())) {
                    continue;
                } else {
                    store.retainProvisionedSessionForTermination(session.localId(), session.roomEpoch(),
                            provision.sessionId(), clock.instant());
                    MediaIntegrationStore.Session current = store.sessionById(session.localId()).orElse(session);
                    UUID termination = store.requestTermination(session.localId(), clock.instant());
                    terminate(store.sessionById(session.localId()).orElse(current), termination);
                }
            } catch (StreamingServerClient.StreamingApiException e) {
                if ("VOICE_SESSION_EXPIRED".equals(e.code())) {
                    store.provisioningExpired(session.localId(), session.provisionOperationId(), clock.instant());
                } else {
                    store.operationRetry(session.provisionOperationId(), clock.instant().plusSeconds(2));
                }
            } catch (RuntimeException e) {
                store.operationRetry(session.provisionOperationId(), clock.instant().plusSeconds(2));
            }
        }
    }

    @Scheduled(fixedDelay = 2_000, initialDelay = 2_000)
    public void retryPendingTerminations() {
        for (MediaIntegrationStore.Session session : store.terminationOperationsDue(clock.instant())) {
            if (session.terminationOperationId() == null) continue;
            if (session.mediaSessionId() == null && session.roomEpoch() != null) {
                MediaIntegrationStore.Room room = store.roomByChannel(session.channelId()).orElse(null);
                if (room != null) {
                    try {
                        Participant provision = streaming.provision(room.roomId(), session.roomEpoch(),
                                session.provisionOperationId().toString(), session.participantId(),
                                new Capabilities(true, session.publishAudio(), session.publishVideo()));
                        store.retainProvisionedSessionForTermination(session.localId(), session.roomEpoch(),
                                provision.sessionId(), clock.instant());
                        session = store.sessionById(session.localId()).orElse(session);
                    } catch (RuntimeException e) {
                        store.operationRetry(session.terminationOperationId(), clock.instant().plusSeconds(2));
                        continue;
                    }
                }
            }
            terminate(session, session.terminationOperationId());
        }
    }

    @Scheduled(fixedDelay = 1_000, initialDelay = 1_000)
    public void processPendingCapabilityChanges() {
        for (MediaIntegrationStore.CapabilityOperation operation : store.capabilityOperationsDue(clock.instant())) {
            MediaIntegrationStore.Session session = operation.session();
            VoiceChannelAccess.VoiceChannel channel = access.find(session.channelId()).orElse(null);
            if (!canRemainConnected(channel, session)) {
                store.capabilityOperationCancelled(session.localId(), operation.operationId(), clock.instant());
                UUID termination = store.requestTermination(session.localId(), clock.instant());
                terminate(session, termination);
                continue;
            }
            boolean audio = channel.permissions(session.userId()).contains(Permission.SPEAK);
            boolean video = channel.permissions(session.userId()).contains(Permission.VIDEO);
            if (audio != operation.publishAudio() || video != operation.publishVideo()) {
                store.requestCapabilityUpdate(session.localId(), audio, video, clock.instant());
                continue;
            }
            MediaIntegrationStore.Room room = store.roomByChannel(session.channelId()).orElse(null);
            if (room == null || session.roomEpoch() == null || session.mediaSessionId() == null) continue;
            try {
                CapabilityUpdate updated = streaming.updateCapabilities(room.roomId(), session.roomEpoch(),
                        session.participantId(), session.capabilityVersion().toString(),
                        operation.operationId().toString(),
                        new Capabilities(true, operation.publishAudio(), operation.publishVideo()));
                store.capabilitiesApplied(session.localId(), operation.operationId(), operation.publishAudio(),
                        operation.publishVideo(), updated.capabilityVersion(), updated.leaseExpiresAt(), clock.instant());
            } catch (StreamingServerClient.StreamingApiException e) {
                if ("VOICE_STALE".equals(e.code()) && refreshSnapshot(room, session.channelId())) {
                    store.capabilityOperationCancelled(session.localId(), operation.operationId(), clock.instant());
                    store.requestCapabilityUpdate(session.localId(), audio, video, clock.instant());
                    continue;
                }
                store.operationRetry(operation.operationId(), clock.instant().plusSeconds(2));
            } catch (RuntimeException e) {
                store.operationRetry(operation.operationId(), clock.instant().plusSeconds(2));
            }
        }
    }

    @Scheduled(fixedDelay = 1_000, initialDelay = 1_000)
    public void renewAuthorizedLeases() {
        Instant now = clock.instant();
        for (MediaIntegrationStore.LeaseOperation operation : store.leaseOperationsDue(now)) {
            MediaIntegrationStore.Session session = operation.session();
            if (store.hasPendingTermination(session.localId()) || store.hasPendingCapabilityUpdate(session.localId())) {
                store.leaseRetry(session.localId(), now.plusSeconds(2));
                continue;
            }
            VoiceChannelAccess.VoiceChannel channel = access.find(session.channelId()).orElse(null);
            if (!canRemainConnected(channel, session)) {
                store.requestTermination(session.localId(), now);
                continue;
            }
            boolean audio = channel.permissions(session.userId()).contains(Permission.SPEAK);
            boolean video = channel.permissions(session.userId()).contains(Permission.VIDEO);
            if (audio != session.publishAudio() || video != session.publishVideo()) {
                store.requestCapabilityUpdate(session.localId(), audio, video, now);
                store.leaseRetry(session.localId(), now.plusSeconds(2));
                continue;
            }
            if (session.leaseExpiresAt() == null || !session.leaseExpiresAt().isAfter(now)) {
                store.requestTermination(session.localId(), now);
                continue;
            }
            MediaIntegrationStore.Room room = store.roomByChannel(session.channelId()).orElse(null);
            if (room == null || session.roomEpoch() == null || session.mediaSessionId() == null) {
                store.leaseRetry(session.localId(), now.plusSeconds(2));
                continue;
            }
            try {
                Lease lease = streaming.renewLease(room.roomId(), session.roomEpoch(), session.participantId(),
                        session.capabilityVersion().toString(), session.mediaSessionId(),
                        operation.operationId().toString());
                if (lease.leaseExpiresAt() == null || !lease.leaseExpiresAt().isAfter(now)
                        || lease.leaseExpiresAt().isAfter(now.plusSeconds(65))) {
                    store.requestTermination(session.localId(), now);
                    continue;
                }
                store.updateLease(session.localId(), lease.capabilityVersion(), lease.leaseGeneration(),
                        lease.leaseExpiresAt(), now);
            } catch (StreamingServerClient.StreamingApiException e) {
                if ("VOICE_STALE".equals(e.code()) && refreshSnapshot(room, session.channelId())) {
                    store.resetLeaseOperation(session.localId(), now.plusSeconds(1));
                    continue;
                }
                store.leaseRetry(session.localId(), now.plusSeconds(2));
            } catch (RuntimeException e) {
                store.leaseRetry(session.localId(), now.plusSeconds(2));
            }
        }
    }

    private boolean refreshSnapshot(MediaIntegrationStore.Room room, long channelId) {
        try {
            Roster roster = streaming.roster(room.roomId(), null, null);
            store.applyRosterState(channelId, roster.roomEpoch(), new java.math.BigInteger(roster.snapshotVersion()),
                    roster.state(), roster.participants().stream().map(p -> new MediaIntegrationStore.RosterState(
                            p.participantId(), p.state(), p.capabilityVersion(), p.leaseGeneration(),
                            p.leaseExpiresAt(), p.capabilities().publishAudio(), p.capabilities().publishVideo(),
                            mediaSources(p.media()))).toList(), clock.instant());
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean canRemainConnected(VoiceChannelAccess.VoiceChannel channel,
                                              MediaIntegrationStore.Session session) {
        return channel != null && channel.voice() && channel.members().contains(session.userId())
                && channel.permissions(session.userId()).contains(Permission.VIEW_CHANNEL)
                && channel.permissions(session.userId()).contains(Permission.CONNECT_VOICE);
    }

    private VoiceChannelAccess.VoiceChannel authorizedChannel(long channelId, long userId, boolean requireVoice) {
        VoiceChannelAccess.VoiceChannel channel = access.find(channelId).orElseThrow(() -> apiFailure("VOICE_NOT_FOUND"));
        var permissions = channel.permissions(userId);
        if (!channel.members().contains(userId) || !permissions.contains(Permission.VIEW_CHANNEL)) {
            throw apiFailure("VOICE_NOT_FOUND");
        }
        if (requireVoice && !channel.voice()) throw apiFailure("VOICE_NOT_CHANNEL");
        return channel;
    }

    private MediaGatewayResponse sessionReply(MediaGatewayRequest request, VoiceChannelAccess.VoiceChannel channel,
                                             MediaIntegrationStore.Room room, MediaIntegrationStore.Session session,
                                             String lifecycle, ClientConnection connection, String credentialGeneration,
                                             String resumeHandle, String leaseGeneration, Instant leaseExpiresAt) {
        if ((connection == null) != (credentialGeneration == null)
                || (credentialGeneration != null && !unsignedDecimal(credentialGeneration))) {
            throw apiFailure("UNAVAILABLE");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("channelId", channel.channelId());
        body.put("voiceSessionId", session.localId().toString());
        body.put("sessionId", session.mediaSessionId());
        body.put("state", lifecycle);
        body.put("canSpeak", session.publishAudio());
        body.put("canVideo", session.publishVideo());
        body.put("roomEpoch", room.roomEpoch());
        body.put("roomVersion", room.appliedVersion().toString());
        body.put("leaseGeneration", leaseGeneration);
        body.put("leaseExpiresAt", leaseExpiresAt);
        body.put("resumeHandle", resumeHandle);
        if (credentialGeneration != null) body.put("credentialGeneration", credentialGeneration);
        if (connection != null) {
            body.put("clientConnection", Map.of("signalingUrl", connection.signalingUrl(),
                    "tokenExpiresAt", connection.tokenExpiresAt()));
        }
        return response(request, EventType.VOICE_SESSION, body);
    }

    private MediaGatewayResponse response(MediaGatewayRequest request, EventType type, Object body) {
        return new MediaGatewayResponse(request.requestId(), type, mapper.valueToTree(body), null, null);
    }

    private void validateConnection(ClientConnection connection) {
        if (connection == null || connection.signalingUrl() == null || connection.tokenExpiresAt() == null
                || properties.publicMediaOrigin() == null || properties.publicMediaOrigin().isBlank()) {
            throw apiFailure("UNAVAILABLE");
        }

        try {
            URI actual = URI.create(connection.signalingUrl());
            URI expected = URI.create(properties.publicMediaOrigin());
            if (!"wss".equalsIgnoreCase(actual.getScheme()) || !sameOrigin(actual, expected)
                    || actual.getRawFragment() != null || !hasOnlyAuthorizationQuery(actual.getRawQuery())
                    || connection.tokenExpiresAt().isBefore(clock.instant())
                    || connection.tokenExpiresAt().isAfter(clock.instant().plusSeconds(60))) {
                throw apiFailure("UNAVAILABLE");
            }
        } catch (IllegalArgumentException e) {
            throw apiFailure("UNAVAILABLE");
        }
    }

    private static boolean validProvisionMetadata(Participant provision, MediaIntegrationStore.Room room,
                                                  MediaIntegrationStore.Session session) {
        return provision != null && session.participantId().equals(provision.participantId())
                && room.roomEpoch().equals(provision.roomEpoch())
                && provision.sessionId() != null && !provision.sessionId().isBlank()
                && ("PROVISIONED".equals(provision.state()) || "RECONNECTING".equals(provision.state())
                || "JOINED".equals(provision.state()))
                && unsignedDecimal(provision.capabilityVersion())
                && unsignedDecimal(provision.leaseGeneration())
                && provision.leaseExpiresAt() != null;
    }

    private static boolean validCredentialMetadata(CredentialIssue issue, MediaIntegrationStore.Room room,
                                                   MediaIntegrationStore.Session session) {
        if (issue == null || !session.participantId().equals(issue.participantId())
                || !session.mediaSessionId().equals(issue.sessionId())
                || !room.roomEpoch().equals(issue.roomEpoch())
                || !("PROVISIONED".equals(issue.state()) || "RECONNECTING".equals(issue.state()))
                || !unsignedDecimal(issue.credentialGeneration())
                || !unsignedDecimal(issue.capabilityVersion())
                || !unsignedDecimal(issue.leaseGeneration()) || issue.leaseExpiresAt() == null) return false;
        return issue.credentialAvailable() == (issue.clientConnection() != null);
    }

    private static boolean unsignedDecimal(String value) {
        if (value == null || value.isEmpty() || value.length() > 20
                || !value.matches("0|[1-9][0-9]*")) return false;
        return new java.math.BigInteger(value).compareTo(new java.math.BigInteger("99999999999999999999")) <= 0;
    }

    private static boolean sameOrigin(URI actual, URI expected) {
        int actualPort = actual.getPort() < 0 ? 443 : actual.getPort();
        int expectedPort = expected.getPort() < 0 ? 443 : expected.getPort();
        return "wss".equalsIgnoreCase(expected.getScheme()) && actualPort == expectedPort
                && actual.getHost() != null && actual.getHost().equalsIgnoreCase(expected.getHost());
    }

    private static boolean hasOnlyAuthorizationQuery(String query) {
        return query != null && query.startsWith("authorization=") && !query.contains("&")
                && query.length() > "authorization=".length();
    }

    private static List<MediaIntegrationStore.MediaSource> mediaSources(List<MediaSource> media) {
        if (media == null) return List.of();
        return media.stream().map(source -> new MediaIntegrationStore.MediaSource(source.sourceId(),
                source.sourceKind(), source.streamId(), source.mediaKind(), source.ssrc(), source.state())).toList();
    }

    private String randomHandle() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String digest(String value) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static StreamingServerClient.StreamingApiException apiFailure(String code) {
        return new StreamingServerClient.StreamingApiException(code);
    }

    private static String safeMessage(String code) {
        return switch (code) {
            case "FORBIDDEN" -> "Voice access is not permitted";
            case "VOICE_NOT_CHANNEL" -> "The selected channel is not a voice channel";
            case "VOICE_NOT_FOUND" -> "Voice channel not found";
            case "VOICE_SESSION_EXPIRED" -> "Voice session expired";
            case "VOICE_SESSION_CONFLICT", "VOICE_STALE" -> "Voice session changed; reconnect and try again";
            case "RATE_LIMITED" -> "Voice request rate limited";
            default -> "Voice service temporarily unavailable";
        };
    }
}
