package com.discussit.media;

import com.discussit.common.acl.Permission;
import com.discussit.common.acl.PermissionSet;
import com.discussit.common.messaging.Event;
import com.discussit.common.messaging.EventType;
import com.discussit.common.messaging.MediaRequest;
import com.discussit.common.messaging.MediaResponse;
import com.discussit.common.messaging.RedisKeys;
import com.discussit.common.messaging.Topology;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Request/reply endpoint for the C++ RTC-over-WebSocket MCU. The MCU validates the user's JWT on its own
 * WebSocket, then asks here whether the user may join a voice channel (and with which capabilities), and reports
 * when users leave. Replies go to the request's {@code reply_to} with the same {@code correlation_id}.
 */
@Component
public class MediaRpcHandler {

    private final VoiceChannelAccess access;
    private final StringRedisTemplate redis;
    private final RabbitTemplate rabbit;
    private final ObjectMapper mapper;

    public MediaRpcHandler(VoiceChannelAccess access, StringRedisTemplate redis, RabbitTemplate rabbit,
                           ObjectMapper mapper) {
        this.access = access;
        this.redis = redis;
        this.rabbit = rabbit;
        this.mapper = mapper;
    }

    @RabbitListener(queues = Topology.MEDIA_RPC_QUEUE)
    public MediaResponse handle(MediaRequest request) {
        if (request == null || request.type() == null) {
            return MediaResponse.denied("INVALID_REQUEST");
        }
        Optional<VoiceChannelAccess.VoiceChannel> found = access.find(request.channelId());
        return switch (request.type()) {
            case JOIN -> join(request, found);
            case LEAVE -> leave(request, found);
        };
    }

    private MediaResponse join(MediaRequest request, Optional<VoiceChannelAccess.VoiceChannel> found) {
        if (found.isEmpty() || !found.get().voice()) {
            return MediaResponse.denied("UNKNOWN_CHANNEL");
        }
        VoiceChannelAccess.VoiceChannel channel = found.get();
        PermissionSet perms = channel.permissions(request.userId());
        if (!perms.contains(Permission.CONNECT_VOICE)) {
            return MediaResponse.denied("FORBIDDEN");
        }
        redis.opsForSet().add(RedisKeys.voiceParticipants(channel.channelId()), Long.toString(request.userId()));
        publishVoiceState(channel, request, true);
        return new MediaResponse(true, null, perms.contains(Permission.SPEAK), perms.contains(Permission.VIDEO),
                participants(channel.channelId()));
    }

    private MediaResponse leave(MediaRequest request, Optional<VoiceChannelAccess.VoiceChannel> found) {
        Long removed = redis.opsForSet().remove(RedisKeys.voiceParticipants(request.channelId()),
                Long.toString(request.userId()));
        if (removed != null && removed > 0) {
            found.ifPresent(channel -> publishVoiceState(channel, request, false));
        }
        return new MediaResponse(true, null, false, false, participants(request.channelId()));
    }

    private List<Long> participants(long channelId) {
        Set<String> ids = redis.opsForSet().members(RedisKeys.voiceParticipants(channelId));
        return ids == null ? List.of() : ids.stream().map(Long::parseLong).sorted().toList();
    }

    /** Voice presence follows channel visibility, like messages do. */
    private void publishVoiceState(VoiceChannelAccess.VoiceChannel channel, MediaRequest request, boolean joined) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("channelId", channel.channelId());
        body.put("userId", request.userId());
        body.put("joined", joined);
        Event event = new Event(EventType.VOICE_STATE, null, channel.guildId(), mapper.valueToTree(body));
        List<Long> viewers = channel.members().stream()
                .filter(id -> channel.permissions(id).contains(Permission.VIEW_CHANNEL))
                .toList();
        if (viewers.size() == channel.members().size()) {
            rabbit.convertAndSend(Topology.EVENTS_EXCHANGE, Topology.guildKey(channel.guildId()), event);
        } else {
            viewers.forEach(id -> rabbit.convertAndSend(Topology.EVENTS_EXCHANGE, Topology.userKey(id), event));
        }
    }
}
