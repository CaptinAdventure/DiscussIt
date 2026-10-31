package com.discussit.media;

import com.discussit.common.acl.Permission;
import com.discussit.common.messaging.Topology;
import com.discussit.common.messaging.VoiceAccessInvalidation;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.List;

@Component
public class VoiceAccessInvalidationHandler {
    private final VoiceChannelAccess access;
    private final MediaIntegrationStore store;
    private final Clock clock = Clock.systemUTC();

    public VoiceAccessInvalidationHandler(VoiceChannelAccess access, MediaIntegrationStore store) {
        this.access = access;
        this.store = store;
    }

    @RabbitListener(queues = Topology.MEDIA_INVALIDATION_QUEUE)
    public void invalidate(VoiceAccessInvalidation invalidation) {
        if (invalidation == null || invalidation.eventId() == null) return;
        List<Long> channels = invalidation.channelId() == null
                ? access.voiceChannelsInGuild(invalidation.guildId()) : List.of(invalidation.channelId());
        for (long channelId : channels) {
            VoiceChannelAccess.VoiceChannel channel = access.find(channelId).orElse(null);
            for (MediaIntegrationStore.Session session : store.sessionsInChannel(channelId)) {
                if (invalidation.userId() != null && invalidation.userId() != session.userId()) continue;
                if (channel == null || !channel.voice() || !channel.members().contains(session.userId())
                        || !channel.permissions(session.userId()).contains(Permission.VIEW_CHANNEL)
                        || !channel.permissions(session.userId()).contains(Permission.CONNECT_VOICE)) {
                    store.requestTermination(session.localId(), clock.instant());
                    continue;
                }
                boolean audio = channel.permissions(session.userId()).contains(Permission.SPEAK);
                boolean video = channel.permissions(session.userId()).contains(Permission.VIDEO);
                if (audio != session.publishAudio() || video != session.publishVideo()
                        || session.capabilityOperationId() != null) {
                    store.requestCapabilityUpdate(session.localId(), audio, video, clock.instant());
                }
            }
        }
    }
}
