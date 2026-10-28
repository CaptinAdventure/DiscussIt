package com.discussit.media;

import com.discussit.common.acl.AclEntry;
import com.discussit.common.acl.Permission;
import com.discussit.common.acl.PermissionSet;
import com.discussit.common.messaging.Event;
import com.discussit.common.messaging.EventType;
import com.discussit.common.messaging.MediaRequest;
import com.discussit.common.messaging.MediaResponse;
import com.discussit.common.messaging.Topology;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MediaRpcHandlerTest {

    private static final String KEY = "voice:5:participants";

    private VoiceChannelAccess access;
    private SetOperations<String, String> sets;
    private RabbitTemplate rabbit;
    private MediaRpcHandler handler;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        access = mock(VoiceChannelAccess.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        sets = mock(SetOperations.class);
        when(redis.opsForSet()).thenReturn(sets);
        rabbit = mock(RabbitTemplate.class);
        handler = new MediaRpcHandler(access, redis, rabbit, new ObjectMapper());
    }

    private void channel(boolean voice, List<AclEntry> acl) {
        when(access.find(5)).thenReturn(Optional.of(
                new VoiceChannelAccess.VoiceChannel(5, 1, 10, voice, List.of(10L, 20L, 30L), acl)));
    }

    private static final AclEntry EVERYONE = AclEntry.everyone(null, PermissionSet.DEFAULT_EVERYONE, PermissionSet.NONE);

    @Test
    void memberJoinsWithCapabilitiesAndGuildIsNotified() {
        channel(true, List.of(EVERYONE, AclEntry.user(5L, 20, PermissionSet.NONE, PermissionSet.of(Permission.VIDEO))));
        when(sets.members(KEY)).thenReturn(Set.of("20", "10"));

        MediaResponse response = handler.handle(new MediaRequest(MediaRequest.Type.JOIN, 20, 5, "mcu-0"));

        assertThat(response.allowed()).isTrue();
        assertThat(response.canSpeak()).isTrue();
        assertThat(response.canVideo()).isFalse();
        assertThat(response.participants()).containsExactly(10L, 20L);
        verify(sets).add(KEY, "20");
        ArgumentCaptor<Event> event = ArgumentCaptor.forClass(Event.class);
        verify(rabbit).convertAndSend(eq(Topology.EVENTS_EXCHANGE), eq("guild.1"), event.capture());
        assertThat(event.getValue().type()).isEqualTo(EventType.VOICE_STATE);
        assertThat(event.getValue().payload().get("joined").asBoolean()).isTrue();
    }

    @Test
    void deniesWithoutConnectPermission() {
        channel(true, List.of(EVERYONE, AclEntry.user(5L, 20, PermissionSet.NONE, PermissionSet.of(Permission.CONNECT_VOICE))));

        MediaResponse response = handler.handle(new MediaRequest(MediaRequest.Type.JOIN, 20, 5, "mcu-0"));

        assertThat(response.allowed()).isFalse();
        assertThat(response.reason()).isEqualTo("FORBIDDEN");
        verify(sets, never()).add(anyString(), any(String[].class));
        verify(rabbit, never()).convertAndSend(anyString(), anyString(), any(Object.class));
    }

    @Test
    void deniesNonMembersTextChannelsAndUnknownChannels() {
        channel(true, List.of(EVERYONE));
        assertThat(handler.handle(new MediaRequest(MediaRequest.Type.JOIN, 99, 5, "mcu-0")).reason()).isEqualTo("FORBIDDEN");

        channel(false, List.of(EVERYONE));
        assertThat(handler.handle(new MediaRequest(MediaRequest.Type.JOIN, 20, 5, "mcu-0")).reason()).isEqualTo("UNKNOWN_CHANNEL");

        when(access.find(6)).thenReturn(Optional.empty());
        assertThat(handler.handle(new MediaRequest(MediaRequest.Type.JOIN, 20, 6, "mcu-0")).allowed()).isFalse();
        assertThat(handler.handle(null).reason()).isEqualTo("INVALID_REQUEST");
    }

    @Test
    void privateChannelVoiceStateGoesOnlyToViewers() {
        PermissionSet view = PermissionSet.of(Permission.VIEW_CHANNEL);
        channel(true, List.of(EVERYONE,
                AclEntry.everyone(5L, PermissionSet.NONE, view),
                AclEntry.user(5L, 20, view, PermissionSet.NONE)));
        when(sets.members(KEY)).thenReturn(Set.of("20"));

        assertThat(handler.handle(new MediaRequest(MediaRequest.Type.JOIN, 20, 5, "mcu-0")).allowed()).isTrue();

        verify(rabbit).convertAndSend(eq(Topology.EVENTS_EXCHANGE), eq("user.10"), any(Event.class));
        verify(rabbit).convertAndSend(eq(Topology.EVENTS_EXCHANGE), eq("user.20"), any(Event.class));
        verify(rabbit, never()).convertAndSend(eq(Topology.EVENTS_EXCHANGE), eq("user.30"), any(Event.class));
        verify(rabbit, never()).convertAndSend(eq(Topology.EVENTS_EXCHANGE), eq("guild.1"), any(Event.class));
    }

    @Test
    void leaveRemovesParticipantAndNotifiesOnlyWhenPresent() {
        channel(true, List.of(EVERYONE));
        when(sets.remove(KEY, "20")).thenReturn(1L, 0L);
        when(sets.members(KEY)).thenReturn(Set.of());

        assertThat(handler.handle(new MediaRequest(MediaRequest.Type.LEAVE, 20, 5, "mcu-0")).allowed()).isTrue();
        assertThat(handler.handle(new MediaRequest(MediaRequest.Type.LEAVE, 20, 5, "mcu-0")).participants()).isEmpty();

        verify(rabbit).convertAndSend(eq(Topology.EVENTS_EXCHANGE), eq("guild.1"), any(Event.class));
    }
}
