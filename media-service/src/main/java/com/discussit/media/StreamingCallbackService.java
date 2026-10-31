package com.discussit.media;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.discussit.common.messaging.Event;
import com.discussit.common.messaging.EventType;
import com.discussit.common.messaging.Topology;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.LinkedHashMap;

import static com.discussit.media.StreamingApiModels.*;

@Service
public class StreamingCallbackService {
    private static final int MAX_BODY_BYTES = 256 * 1024;
    private static final long MAX_SKEW_SECONDS = 300;

    private final MediaIntegrationStore store;
    private final StreamingServerClient streaming;
    private final StreamingServerProperties properties;
    private final ObjectMapper mapper;
    private final VoiceChannelAccess access;
    private final RabbitTemplate rabbit;
    private final Clock clock = Clock.systemUTC();

    public StreamingCallbackService(MediaIntegrationStore store, StreamingServerClient streaming,
                                    StreamingServerProperties properties, ObjectMapper mapper,
                                    VoiceChannelAccess access, RabbitTemplate rabbit) {
        this.store = store;
        this.streaming = streaming;
        this.properties = properties;
        this.mapper = mapper;
        this.access = access;
        this.rabbit = rabbit;
    }

    public boolean sourceAllowed(String peerAddress) {
        return sourceAllowed(peerAddress, List.of());
    }

    public boolean sourceAllowed(String peerAddress, List<String> forwardedForHeaders) {
        if (matchesAny(peerAddress, properties.callbackTrustedProxyCidrs())) {
            List<String> hops = new ArrayList<>();
            if (forwardedForHeaders != null) {
                for (String header : forwardedForHeaders) {
                    if (header != null) {
                        for (String hop : header.split(",", -1)) hops.add(hop.strip());
                    }
                }
            }
            if (hops.isEmpty()) return false;
            String source = peerAddress;
            for (int i = hops.size() - 1; i >= 0; i--) {
                if (!matchesAny(source, properties.callbackTrustedProxyCidrs())) break;
                source = hops.get(i);
                if (!isAddressLiteral(source)) return false;
            }
            return matchesAny(source, properties.callbackCidrs());
        }
        return matchesAny(peerAddress, properties.callbackCidrs());
    }

    private static boolean matchesAny(String address, String cidrs) {
        if (!isAddressLiteral(address) || cidrs == null || cidrs.isBlank()) return false;
        try {
            byte[] candidate = java.net.InetAddress.getByName(address).getAddress();
            for (String value : cidrs.split(",")) {
                String[] parts = value.strip().split("/", -1);
                if (parts.length > 2) continue;
                if (!isAddressLiteral(parts[0])) continue;
                byte[] network = java.net.InetAddress.getByName(parts[0]).getAddress();
                int bits = parts.length == 1 ? network.length * 8 : Integer.parseInt(parts[1]);
                if (candidate.length != network.length || bits < 0 || bits > network.length * 8) continue;
                int fullBytes = bits / 8;
                int remainingBits = bits % 8;
                boolean match = true;
                for (int i = 0; i < fullBytes; i++) match &= candidate[i] == network[i];
                if (match && remainingBits > 0) {
                    int mask = 0xff << (8 - remainingBits);
                    match = (candidate[fullBytes] & mask) == (network[fullBytes] & mask);
                }
                if (match) return true;
            }
        } catch (Exception ignored) {
            return false;
        }
        return false;
    }

    private static boolean isAddressLiteral(String value) {
        if (value == null || !value.matches("[0-9a-fA-F:.]+")) return false;
        return value.contains(":") || value.matches("\\d{1,3}(\\.\\d{1,3}){3}");
    }

    public void receive(String timestampHeader, String eventIdHeader, String keyId, String signature, byte[] rawBody) {
        if (rawBody == null || rawBody.length == 0 || rawBody.length > MAX_BODY_BYTES) {
            throw new InvalidCallbackException();
        }
        long timestamp;
        UUID eventId;
        try {
            timestamp = Long.parseLong(timestampHeader);
            eventId = UUID.fromString(eventIdHeader);
        } catch (RuntimeException e) {
            throw new InvalidCallbackException();
        }
        long now = clock.instant().getEpochSecond();
        if (timestamp < now - MAX_SKEW_SECONDS || timestamp > now + MAX_SKEW_SECONDS
                || !validSignature(timestampHeader, eventIdHeader,
                keyId, signature, rawBody)) {
            throw new InvalidCallbackException();
        }
        JsonNode envelope;
        try {
            envelope = mapper.readTree(rawBody);
        } catch (Exception e) {
            throw new InvalidCallbackException();
        }
        String eventType = envelope.path("eventType").asText();
        String occurredAt = envelope.path("occurredAt").asText();
        if (envelope.path("schemaVersion").asInt(-1) != 2
                || !eventId.toString().equals(envelope.path("eventId").asText())
                || properties.tenantId() == null
                || !properties.tenantId().equals(envelope.path("tenantId").asText())
                || envelope.path("roomId").asText().isBlank()
                || envelope.path("roomEpoch").asText().isBlank()
                || !decimal(envelope.path("roomVersion").asText())
                || !List.of("room.created", "room.ended", "participant.provisioned", "participant.joined",
                        "participant.reconnecting", "participant.ended", "participant.capabilities.updated",
                        "participant.media.updated").contains(eventType)
                || instant(occurredAt) == null
                || !envelope.path("changes").isArray()
                || (eventType.startsWith("room.") && !envelope.path("changes").isEmpty())
                || ("room.ended".equals(eventType) && !"ENDED".equals(envelope.path("state").asText()))) {
            throw new InvalidCallbackException();
        }
        String roomId = envelope.path("roomId").asText();
        String epoch = envelope.path("roomEpoch").asText();
        BigInteger version = new BigInteger(envelope.path("roomVersion").asText());
        boolean stored = store.persistCallback(new MediaIntegrationStore.PendingCallback(eventId, roomId, epoch,
                version, new String(rawBody, StandardCharsets.UTF_8), false, null), clock.instant());
        MediaIntegrationStore.Room room = store.roomByExternalId(roomId).orElse(null);
        if (room == null) return;
        if (!stored || room.roomEpoch() == null || !epoch.equals(room.roomEpoch())
                || version.compareTo(room.appliedVersion()) > 0
                && !version.equals(room.appliedVersion().add(BigInteger.ONE))) {
            reconcile(room, version);
        } else if (version.compareTo(room.appliedVersion()) <= 0) {
            store.discardPendingCallback(eventId);
        }
        drain(roomId, epoch);
    }

    @Scheduled(fixedDelay = 30_000, initialDelay = 10_000)
    public void reconcileActiveRooms() {
        for (MediaIntegrationStore.Room room : store.roomsForReconciliation()) {
            try {
                reconcile(room, null);
                drain(room.roomId(), room.roomEpoch());
            } catch (RuntimeException ignored) {
                // A failed snapshot leaves the projection stale and is retried on the next pass.
            }
        }
        store.cleanupCallbackReceipts(clock.instant().minusSeconds(48 * 60 * 60));
    }

    private void drain(String roomId, String epoch) {
        MediaIntegrationStore.Room room = store.roomByExternalId(roomId).orElse(null);
        if (room == null || !epoch.equals(room.roomEpoch())) return;
        for (MediaIntegrationStore.PendingCallback pending : store.pendingCallbacks(roomId, epoch)) {
            if (pending.reconcileRequired() || pending.envelope() == null) {
                reconcile(room, pending.requiredVersion() == null ? pending.roomVersion() : pending.requiredVersion());
                return;
            }
            if (pending.roomVersion().compareTo(room.appliedVersion()) <= 0) {
                store.discardPendingCallback(pending.eventId());
                continue;
            }
            if (!pending.roomVersion().equals(room.appliedVersion().add(BigInteger.ONE))) {
                reconcile(room, pending.roomVersion());
                return;
            }
            JsonNode envelope;
            try {
                envelope = mapper.readTree(pending.envelope());
            } catch (Exception e) {
                reconcile(room, pending.roomVersion());
                return;
            }
            if (!applyDelta(room, pending, envelope)) {
                reconcile(room, pending.roomVersion());
                return;
            }
            room = store.roomByExternalId(roomId).orElse(room);
            if (room.appliedVersion().compareTo(pending.roomVersion()) >= 0) {
                publishVisibleState(room.channelId(), room.roomEpoch(), room.appliedVersion());
            }
        }
    }

    private boolean applyDelta(MediaIntegrationStore.Room room, MediaIntegrationStore.PendingCallback pending,
                               JsonNode envelope) {
        String eventType = envelope.path("eventType").asText();
        boolean ended = "room.ended".equals(eventType);
        List<MediaIntegrationStore.CallbackState> changes = new ArrayList<>();
        JsonNode changeNodes = envelope.path("changes");
        if (!changeNodes.isArray()) return false;
        for (JsonNode change : changeNodes) {
            String participantId = change.path("participantId").asText();
            String mediaSessionId = change.path("sessionId").asText();
            if (participantId.isBlank() || mediaSessionId.isBlank()) {
                return false;
            }
            JsonNode capabilities = change.path("capabilities");
            String participantVersion = change.path("participantVersion").asText();
            String state = change.path("state").asText();
            if (!decimal(participantVersion)
                    || !capabilities.path("connect").isBoolean()
                    || !capabilities.path("publishAudio").isBoolean()
                    || !capabilities.path("publishVideo").isBoolean()
                    || !List.of("PROVISIONED", "JOINED", "RECONNECTING", "ENDED").contains(state)) {
                return false;
            }
            if (store.sessionByParticipant(room.channelId(), participantId, pending.roomEpoch())
                    .filter(s -> mediaSessionId.equals(s.mediaSessionId())).isEmpty()) return false;
            List<MediaIntegrationStore.MediaSource> media = parseMedia(change.path("media"));
            if (media == null) return false;
            changes.add(new MediaIntegrationStore.CallbackState(participantId, mediaSessionId, state,
                    participantVersion, capabilities.path("publishAudio").asBoolean(),
                    capabilities.path("publishVideo").asBoolean(), media));
        }
        String state = ended ? "ENDED" : envelope.path("state").asText("ACTIVE");
        if (!List.of("ACTIVE", "ENDED").contains(state)) return false;
        return store.applyCallbackEvent(room.channelId(), pending.roomEpoch(), pending.roomVersion(), state,
                changes, pending.eventId(), clock.instant());
    }

    private void reconcile(MediaIntegrationStore.Room room, BigInteger minimumVersion) {
        MediaIntegrationStore.Room before = store.roomByChannel(room.channelId()).orElse(null);
        String minimum = minimumVersion == null ? null : minimumVersion.toString();
        Roster roster = streaming.roster(room.roomId(), null, minimum);
        if (roster == null || roster.roomEpoch() == null || !decimal(roster.snapshotVersion())
                || roster.participants() == null) {
            throw new StreamingServerClient.StreamingApiException("UNAVAILABLE");
        }
        List<MediaIntegrationStore.RosterState> participants = roster.participants().stream()
                .map(p -> new MediaIntegrationStore.RosterState(p.participantId(), p.state(),
                        p.capabilityVersion(), p.leaseGeneration(), p.leaseExpiresAt(),
                        p.capabilities().publishAudio(), p.capabilities().publishVideo(),
                        p.media() == null ? List.of() : p.media().stream().map(m ->
                                new MediaIntegrationStore.MediaSource(m.sourceId(), m.sourceKind(), m.streamId(),
                                        m.mediaKind(), m.ssrc(), m.state())).toList()))
                .toList();
        store.applyRosterState(room.channelId(), roster.roomEpoch(), new BigInteger(roster.snapshotVersion()),
                roster.state(), participants, clock.instant());
        MediaIntegrationStore.Room after = store.roomByChannel(room.channelId()).orElse(null);
        if (after != null && (before == null || !java.util.Objects.equals(before.roomEpoch(), after.roomEpoch())
                || after.appliedVersion().compareTo(before.appliedVersion()) > 0)) {
            if (before != null && before.roomEpoch() != null
                    && !before.roomEpoch().equals(after.roomEpoch())) {
                publishVisibleState(before.channelId(), before.roomEpoch(), before.appliedVersion());
            }
            publishVisibleState(after.channelId(), after.roomEpoch(), after.appliedVersion());
        }
    }

    private void publishVisibleState(long channelId, String epoch, BigInteger roomVersion) {
        VoiceChannelAccess.VoiceChannel channel = access.find(channelId).orElse(null);
        if (channel == null || !channel.voice() || epoch == null) return;
        List<Long> visibleUsers = channel.members().stream()
                .filter(userId -> channel.permissions(userId).contains(
                        com.discussit.common.acl.Permission.VIEW_CHANNEL)).toList();
        if (visibleUsers.isEmpty()) return;
        boolean everyoneCanSee = visibleUsers.size() == channel.members().size();
        for (MediaIntegrationStore.Session session : store.sessionsInEpoch(channelId, epoch)) {
            if (!visibleUsers.contains(session.userId())) continue;
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("channelId", channelId);
            payload.put("userId", session.userId());
            payload.put("voiceSessionId", session.localId().toString());
            payload.put("state", session.observedState());
            payload.put("canSpeak", session.publishAudio());
            payload.put("canVideo", session.publishVideo());
            payload.put("roomEpoch", epoch);
            payload.put("roomVersion", roomVersion.toString());
            payload.put("media", store.mediaSources(session.localId()).stream()
                    .filter(source -> "ACTIVE".equals(source.state()))
                    .map(source -> Map.of("sourceId", source.sourceId(), "streamId", source.streamId(),
                            "sourceKind", source.sourceKind(), "mediaKind", source.mediaKind(),
                            "state", source.state()))
                    .toList());
            Event event = new Event(EventType.VOICE_STATE, null, channel.guildId(), mapper.valueToTree(payload));
            if (everyoneCanSee) {
                rabbit.convertAndSend(Topology.EVENTS_EXCHANGE, Topology.guildKey(channel.guildId()), event);
            } else {
                rabbit.convertAndSend(Topology.EVENTS_EXCHANGE, Topology.userKey(session.userId()), event);
            }
        }
    }

    private boolean validSignature(String timestamp, String eventId, String keyId, String signature, byte[] body) {
        if (keyId == null || signature == null || properties.callbackKeysJson() == null) return false;
        try {
            Map<String, String> keys = mapper.readValue(properties.callbackKeysJson(),
                    new TypeReference<>() { });
            String secret = keys.get(keyId);
            if (secret == null || !signature.startsWith("v1=")) return false;
            byte[] expected = hmac(secret.getBytes(StandardCharsets.UTF_8),
                    concat(("v1\n" + timestamp + "\n" + eventId + "\n").getBytes(StandardCharsets.UTF_8), body));
            byte[] supplied = HexFormat.of().parseHex(signature.substring(3));
            return MessageDigest.isEqual(expected, supplied);
        } catch (Exception e) {
            return false;
        }
    }

    private static byte[] hmac(byte[] secret, byte[] bytes) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret, "HmacSHA256"));
        return mac.doFinal(bytes);
    }

    private static byte[] concat(byte[] prefix, byte[] body) {
        byte[] all = new byte[prefix.length + body.length];
        System.arraycopy(prefix, 0, all, 0, prefix.length);
        System.arraycopy(body, 0, all, prefix.length, body.length);
        return all;
    }

    private static boolean decimal(String value) {
        return value != null && value.matches("0|[1-9][0-9]{0,19}");
    }

    private static Instant instant(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Instant.parse(value);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static List<MediaIntegrationStore.MediaSource> parseMedia(JsonNode media) {
        if (!media.isArray()) return null;
        List<MediaIntegrationStore.MediaSource> result = new ArrayList<>();
        for (JsonNode source : media) {
            if (source.path("sourceId").asText().isBlank()
                    || source.path("sourceKind").asText().isBlank()
                    || source.path("streamId").asText().isBlank()
                    || source.path("mediaKind").asText().isBlank()
                    || !source.path("ssrc").canConvertToLong()
                    || source.path("state").asText().isBlank()) return null;
            result.add(new MediaIntegrationStore.MediaSource(source.path("sourceId").asText(),
                    source.path("sourceKind").asText(), source.path("streamId").asText(),
                    source.path("mediaKind").asText(), source.path("ssrc").asLong(),
                    source.path("state").asText()));
        }
        return result;
    }

    public static final class InvalidCallbackException extends RuntimeException {
    }
}
