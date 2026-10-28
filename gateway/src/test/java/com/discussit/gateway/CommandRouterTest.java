package com.discussit.gateway;

import com.discussit.common.messaging.Command;
import com.discussit.common.messaging.CommandType;
import com.discussit.common.messaging.RedisKeys;
import com.discussit.common.messaging.Topology;
import com.discussit.common.security.AuthenticatedUser;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CommandRouterTest {

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final HashOperations<String, Object, Object> hashes = mock(HashOperations.class);
    private final RabbitTemplate rabbit = mock(RabbitTemplate.class);
    private final CommandRouter router = new CommandRouter(redis, rabbit);
    private final ObjectMapper mapper = new ObjectMapper();
    private final AuthenticatedUser user = new AuthenticatedUser(7, "alice");

    @BeforeEach
    void setUp() {
        when(redis.opsForHash()).thenReturn(hashes);
        when(hashes.get(RedisKeys.GUILD_SHARDS, "42")).thenReturn("3");
        when(hashes.get(RedisKeys.INVITES, "abc")).thenReturn("42");
    }

    @Test
    void routesGuildCommandsToTheOwningShard() {
        router.route(user, CommandType.SEND_MESSAGE, "n", 42L, mapper.createObjectNode());

        ArgumentCaptor<Command> command = ArgumentCaptor.forClass(Command.class);
        verify(rabbit).convertAndSend(eq(Topology.COMMANDS_EXCHANGE), eq("shard.3"), command.capture());
        assertThat(command.getValue().userId()).isEqualTo(7);
        assertThat(command.getValue().username()).isEqualTo("alice");
    }

    @Test
    void guildCreationGoesToPlacement() {
        router.route(user, CommandType.CREATE_GUILD, "n", 99L, mapper.createObjectNode());

        ArgumentCaptor<Command> command = ArgumentCaptor.forClass(Command.class);
        verify(rabbit).convertAndSend(eq(Topology.COMMANDS_EXCHANGE), eq(Topology.PLACEMENT_KEY), command.capture());
        assertThat(command.getValue().guildId()).isNull();
    }

    @Test
    void joinResolvesInviteToGuildShard() {
        router.route(user, CommandType.JOIN_GUILD, "n", null, mapper.createObjectNode().put("inviteCode", "abc"));

        ArgumentCaptor<Command> command = ArgumentCaptor.forClass(Command.class);
        verify(rabbit).convertAndSend(eq(Topology.COMMANDS_EXCHANGE), eq("shard.3"), command.capture());
        assertThat(command.getValue().guildId()).isEqualTo(42L);
    }

    @Test
    void rejectsUnknownGuildsAndInvites() {
        assertThatThrownBy(() -> router.route(user, CommandType.FETCH_GUILD, "n", 1L, null))
                .isInstanceOf(CommandRejectedException.class);
        assertThatThrownBy(() -> router.route(user, CommandType.JOIN_GUILD, "n", null,
                mapper.createObjectNode().put("inviteCode", "nope")))
                .isInstanceOf(CommandRejectedException.class);
        assertThatThrownBy(() -> router.route(user, CommandType.FETCH_GUILD, "n", null, null))
                .isInstanceOf(CommandRejectedException.class);
        verify(rabbit, never()).convertAndSend(anyString(), anyString(), any(Object.class));
    }
}
