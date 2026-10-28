package com.discussit.chat;

import com.discussit.chat.domain.Guild;
import com.discussit.chat.domain.GuildRepository;
import com.discussit.chat.service.CommandException;
import com.discussit.chat.service.CommandHandler;
import com.discussit.chat.service.GuildDirectory;
import com.discussit.common.messaging.Command;
import com.discussit.common.messaging.CommandType;
import com.discussit.common.messaging.Event;
import com.discussit.common.messaging.EventType;
import com.discussit.common.messaging.MentionNotification;
import com.discussit.common.messaging.Topology;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

@SpringBootTest
@ActiveProfiles("test")
class CommandHandlerTest {

    private static final long OWNER = 1;
    private static final long ALICE = 2;
    private static final long BOB = 3;

    record Sent(String routingKey, Object body) {
        Event event() {
            return (Event) body;
        }
    }

    @Autowired
    CommandHandler handler;

    @Autowired
    GuildRepository guilds;

    @Autowired
    ObjectMapper mapper;

    @MockitoBean
    RabbitTemplate rabbit;

    @MockitoBean
    GuildDirectory directory;

    @BeforeEach
    void reset() {
        Mockito.clearInvocations(rabbit, directory);
    }

    @Test
    void createGuildMakesThisShardTheOwner() {
        JsonNode guild = createGuild();

        assertThat(guild.get("shardId").asInt()).isZero();
        assertThat(guild.get("channels")).extracting(c -> c.get("name").asText()).containsExactly("general", "Voice");
        assertThat(guild.get("permissions")).extracting(JsonNode::asText).contains("ADMINISTRATOR");
        verify(directory).registerGuild(guild.get("id").asLong(), 0);
        verify(directory).addMember(OWNER, guild.get("id").asLong());
    }

    @Test
    void inviteJoinAndMessageFanOut() {
        long guildId = createGuild().get("id").asLong();
        join(guildId, ALICE, "alice");
        long general = generalChannel(guildId);

        send(guildId, ALICE, "alice", CommandType.SEND_MESSAGE,
                "{\"channelId\":" + general + ",\"content\":\"hi <@" + OWNER + "> and <@999>\"}");

        Sent created = only(EventType.MESSAGE_CREATED);
        assertThat(created.routingKey()).isEqualTo(Topology.guildKey(guildId));
        assertThat(created.event().payload().get("content").asText()).startsWith("hi");
        MentionNotification mention = (MentionNotification) sent().stream()
                .filter(s -> s.routingKey().equals(Topology.NOTIFY_MENTION_KEY)).findFirst().orElseThrow().body();
        // only real members who can see the channel are notified
        assertThat(mention.mentionedUserIds()).containsExactly(OWNER);
    }

    @Test
    void nonMembersCannotDoAnything() {
        long guildId = createGuild().get("id").asLong();
        long general = generalChannel(guildId);

        assertThatThrownBy(() -> send(guildId, BOB, "bob", CommandType.SEND_MESSAGE,
                "{\"channelId\":" + general + ",\"content\":\"hello\"}"))
                .isInstanceOf(CommandException.class).hasMessageContaining("permission");
        assertThatThrownBy(() -> send(guildId, BOB, "bob", CommandType.FETCH_GUILD, "{}"))
                .isInstanceOf(CommandException.class);
    }

    @Test
    void privateChannelsOnlyReachPermittedMembers() {
        long guildId = createGuild().get("id").asLong();
        join(guildId, ALICE, "alice");
        join(guildId, BOB, "bob");
        long general = generalChannel(guildId);
        send(guildId, OWNER, "owner", CommandType.SET_ACL,
                "{\"channelId\":" + general + ",\"subjectType\":\"EVERYONE\",\"deny\":[\"VIEW_CHANNEL\"]}");
        send(guildId, OWNER, "owner", CommandType.SET_ACL,
                "{\"channelId\":" + general + ",\"subjectType\":\"USER\",\"subjectId\":" + ALICE
                        + ",\"allow\":[\"VIEW_CHANNEL\",\"SEND_MESSAGES\",\"READ_HISTORY\"]}");
        Mockito.clearInvocations(rabbit);

        send(guildId, ALICE, "alice", CommandType.SEND_MESSAGE, "{\"channelId\":" + general + ",\"content\":\"secret\"}");

        assertThat(sent()).filteredOn(s -> s.event().type() == EventType.MESSAGE_CREATED)
                .extracting(Sent::routingKey)
                .containsExactlyInAnyOrder(Topology.userKey(OWNER), Topology.userKey(ALICE));
        assertThatThrownBy(() -> send(guildId, BOB, "bob", CommandType.FETCH_MESSAGES, "{\"channelId\":" + general + "}"))
                .isInstanceOf(CommandException.class);
    }

    @Test
    void aclChangesCannotEscalatePrivileges() {
        long guildId = createGuild().get("id").asLong();
        join(guildId, ALICE, "alice");
        send(guildId, OWNER, "owner", CommandType.SET_ACL,
                "{\"subjectType\":\"USER\",\"subjectId\":" + ALICE + ",\"allow\":[\"MANAGE_ACL\"]}");

        assertThatThrownBy(() -> send(guildId, ALICE, "alice", CommandType.SET_ACL,
                "{\"subjectType\":\"USER\",\"subjectId\":" + ALICE + ",\"allow\":[\"ADMINISTRATOR\"]}"))
                .isInstanceOf(CommandException.class);
    }

    @Test
    void aclEditsCannotLiftDenialsOrRevokeUnheldPermissions() {
        long guildId = createGuild().get("id").asLong();
        join(guildId, ALICE, "alice");
        join(guildId, BOB, "bob");
        long general = generalChannel(guildId);
        // Alice can manage ACLs but is muted, and cannot see #general.
        send(guildId, OWNER, "owner", CommandType.SET_ACL, "{\"subjectType\":\"USER\",\"subjectId\":" + ALICE
                + ",\"allow\":[\"MANAGE_ACL\"],\"deny\":[\"SEND_MESSAGES\"]}");
        send(guildId, OWNER, "owner", CommandType.SET_ACL, "{\"channelId\":" + general
                + ",\"subjectType\":\"USER\",\"subjectId\":" + ALICE + ",\"deny\":[\"VIEW_CHANNEL\"]}");
        send(guildId, OWNER, "owner", CommandType.SET_ACL,
                "{\"subjectType\":\"USER\",\"subjectId\":" + BOB + ",\"allow\":[\"KICK_MEMBERS\"]}");

        // un-muting herself
        assertThatThrownBy(() -> send(guildId, ALICE, "alice", CommandType.SET_ACL,
                "{\"subjectType\":\"USER\",\"subjectId\":" + ALICE + ",\"allow\":[\"MANAGE_ACL\"]}"))
                .isInstanceOf(CommandException.class);
        // opening a channel hidden from her
        assertThatThrownBy(() -> send(guildId, ALICE, "alice", CommandType.SET_ACL, "{\"channelId\":" + general
                + ",\"subjectType\":\"USER\",\"subjectId\":" + ALICE + ",\"allow\":[\"VIEW_CHANNEL\"]}"))
                .isInstanceOf(CommandException.class);
        // revoking a permission she does not hold
        assertThatThrownBy(() -> send(guildId, ALICE, "alice", CommandType.SET_ACL,
                "{\"subjectType\":\"USER\",\"subjectId\":" + BOB + "}"))
                .isInstanceOf(CommandException.class);

        // changing only bits she holds is still allowed
        send(guildId, ALICE, "alice", CommandType.SET_ACL,
                "{\"subjectType\":\"USER\",\"subjectId\":" + BOB + ",\"allow\":[\"KICK_MEMBERS\"],\"deny\":[\"CREATE_INVITE\"]}");
    }

    @Test
    void updatePageValidatesInput() {
        long guildId = createGuild().get("id").asLong();

        assertThatThrownBy(() -> send(guildId, OWNER, "owner", CommandType.UPDATE_PAGE,
                "{\"title\":\"x\",\"accentColor\":\"red;}\"}"))
                .isInstanceOf(CommandException.class);
        assertThatThrownBy(() -> send(guildId, OWNER, "owner", CommandType.UPDATE_PAGE,
                "{\"title\":\"x\",\"bannerUrl\":\"javascript:alert(1)\"}"))
                .isInstanceOf(CommandException.class);

        send(guildId, OWNER, "owner", CommandType.UPDATE_PAGE,
                "{\"title\":\"Rustaceans\",\"tagline\":\"Crabs\",\"accentColor\":\"#ff8800\",\"published\":true}");
        JsonNode page = only(EventType.PAGE_UPDATED).event().payload();
        assertThat(page.get("published").asBoolean()).isTrue();
        assertThat(page.get("accentColor").asText()).isEqualTo("#ff8800");
    }

    @Test
    void commandsForGuildsOfOtherShardsAreRejected() {
        Guild foreign = guilds.save(new Guild("elsewhere", OWNER, 5, Instant.now()));

        assertThatThrownBy(() -> send(foreign.getId(), OWNER, "owner", CommandType.FETCH_GUILD, "{}"))
                .isInstanceOf(CommandException.class)
                .extracting(e -> ((CommandException) e).code()).isEqualTo("WRONG_SHARD");
    }

    @Test
    void leavingRemovesMembership() {
        long guildId = createGuild().get("id").asLong();
        join(guildId, ALICE, "alice");

        send(guildId, ALICE, "alice", CommandType.LEAVE_GUILD, "{}");

        verify(directory).removeMember(ALICE, guildId);
        assertThat(only(EventType.GUILD_LEFT).routingKey()).isEqualTo(Topology.userKey(ALICE));
        assertThatThrownBy(() -> send(guildId, OWNER, "owner", CommandType.LEAVE_GUILD, "{}"))
                .isInstanceOf(CommandException.class);
    }

    // ---- helpers ----

    private JsonNode createGuild() {
        handler.handle(new Command(CommandType.CREATE_GUILD, "n1", OWNER, "owner", null, json("{\"name\":\"Test guild\"}")));
        Event joined = only(EventType.GUILD_JOINED).event();
        Mockito.clearInvocations(rabbit);
        return joined.payload();
    }

    private void join(long guildId, long userId, String username) {
        send(guildId, OWNER, "owner", CommandType.CREATE_INVITE, "{}");
        String code = only(EventType.INVITE_CREATED).event().payload().get("code").asText();
        send(guildId, userId, username, CommandType.JOIN_GUILD, "{\"inviteCode\":\"" + code + "\"}");
        verify(directory).addMember(eq(userId), anyLong());
        Mockito.clearInvocations(rabbit, directory);
    }

    private long generalChannel(long guildId) {
        send(guildId, OWNER, "owner", CommandType.FETCH_GUILD, "{}");
        JsonNode state = only(EventType.GUILD_STATE).event().payload();
        Mockito.clearInvocations(rabbit);
        return state.get("channels").get(0).get("id").asLong();
    }

    private void send(long guildId, long userId, String username, CommandType type, String payload) {
        handler.handle(new Command(type, UUID.randomUUID().toString(), userId, username, guildId, json(payload)));
    }

    private JsonNode json(String json) {
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }

    private List<Sent> sent() {
        return Mockito.mockingDetails(rabbit).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("convertAndSend") && i.getArguments().length == 3)
                .map(i -> new Sent((String) i.getArgument(1), i.getArgument(2)))
                .toList();
    }

    private Sent only(EventType type) {
        List<Sent> matching = sent().stream()
                .filter(s -> s.body() instanceof Event e && e.type() == type)
                .toList();
        assertThat(matching).hasSize(1);
        return matching.get(0);
    }
}
