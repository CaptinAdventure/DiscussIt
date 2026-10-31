package com.discussit.chat.service;

import com.discussit.chat.ShardIdentity;
import com.discussit.chat.domain.AclEntryEntity;
import com.discussit.chat.domain.AclEntryRepository;
import com.discussit.chat.domain.Channel;
import com.discussit.chat.domain.ChannelRepository;
import com.discussit.chat.domain.ChannelType;
import com.discussit.chat.domain.Guild;
import com.discussit.chat.domain.GuildMember;
import com.discussit.chat.domain.GuildMemberRepository;
import com.discussit.chat.domain.GuildPage;
import com.discussit.chat.domain.GuildPageRepository;
import com.discussit.chat.domain.GuildRepository;
import com.discussit.chat.domain.Invite;
import com.discussit.chat.domain.InviteRepository;
import com.discussit.chat.domain.Message;
import com.discussit.chat.domain.MessageRepository;
import com.discussit.common.acl.AclEntry;
import com.discussit.common.acl.Permission;
import com.discussit.common.acl.PermissionSet;
import com.discussit.common.acl.SubjectType;
import com.discussit.common.messaging.Command;
import com.discussit.common.messaging.CommandType;
import com.discussit.common.messaging.Event;
import com.discussit.common.messaging.EventType;
import com.discussit.common.messaging.MentionNotification;
import com.discussit.common.page.GuildPageRules;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Processes client commands for the guilds owned by this shard. Every command is checked against the guild ACL.
 */
@Service
public class CommandHandler {

    static final int MAX_MESSAGE_LENGTH = 2000;
    private static final int MAX_NAME_LENGTH = 100;
    private static final String INVITE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";

    private final GuildRepository guilds;
    private final GuildMemberRepository members;
    private final ChannelRepository channels;
    private final MessageRepository messages;
    private final AclEntryRepository aclEntries;
    private final InviteRepository invites;
    private final GuildPageRepository pages;
    private final EventPublisher publisher;
    private final VoiceAccessInvalidationOutbox voiceInvalidations;
    private final GuildDirectory directory;
    private final ShardIdentity shard;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public CommandHandler(GuildRepository guilds, GuildMemberRepository members, ChannelRepository channels,
                          MessageRepository messages, AclEntryRepository aclEntries, InviteRepository invites,
                          GuildPageRepository pages, EventPublisher publisher, GuildDirectory directory,
                          VoiceAccessInvalidationOutbox voiceInvalidations, ShardIdentity shard, ObjectMapper mapper) {
        this.guilds = guilds;
        this.members = members;
        this.channels = channels;
        this.messages = messages;
        this.aclEntries = aclEntries;
        this.invites = invites;
        this.pages = pages;
        this.publisher = publisher;
        this.voiceInvalidations = voiceInvalidations;
        this.directory = directory;
        this.shard = shard;
        this.mapper = mapper;
        this.clock = Clock.systemUTC();
    }

    @Transactional
    public void handle(Command command) {
        if (command.type() == null) {
            throw CommandException.invalid("Missing command type");
        }
        JsonNode payload = command.payload() == null ? NullNode.instance : command.payload();
        if (command.type() == CommandType.CREATE_GUILD) {
            createGuild(command, payload);
            return;
        }
        GuildContext ctx = load(command.guildId());
        switch (command.type()) {
            case JOIN_GUILD -> joinGuild(command, ctx, payload);
            case LEAVE_GUILD -> leaveGuild(command, ctx);
            case KICK_MEMBER -> kickMember(command, ctx, payload);
            case FETCH_GUILD -> fetchGuild(command, ctx);
            case CREATE_INVITE -> createInvite(command, ctx);
            case CREATE_CHANNEL -> createChannel(command, ctx, payload);
            case SEND_MESSAGE -> sendMessage(command, ctx, payload);
            case FETCH_MESSAGES -> fetchMessages(command, ctx, payload);
            case SET_ACL -> setAcl(command, ctx, payload);
            case UPDATE_PAGE -> updatePage(command, ctx, payload);
            default -> throw CommandException.invalid("Unsupported command");
        }
    }

    private void createGuild(Command command, JsonNode payload) {
        String name = requireName(payload, "name");
        Instant now = clock.instant();
        Guild guild = guilds.save(new Guild(name, command.userId(), shard.id(), now));
        long guildId = guild.getId();
        members.save(new GuildMember(guildId, command.userId(), command.username(), now));
        channels.save(new Channel(guildId, "general", ChannelType.TEXT, 0, now));
        channels.save(new Channel(guildId, "Voice", ChannelType.VOICE, 1, now));
        AclEntryEntity everyone = new AclEntryEntity(guildId, null, SubjectType.EVERYONE, 0);
        everyone.set(PermissionSet.DEFAULT_EVERYONE, PermissionSet.NONE);
        aclEntries.save(everyone);
        pages.save(new GuildPage(guildId, name, GuildPageRules.DEFAULT_ACCENT, now));

        directory.registerGuild(guildId, shard.id());
        directory.addMember(command.userId(), guildId);
        publisher.toUser(command.userId(), event(EventType.GUILD_JOINED, command.nonce(), guildId,
                guildView(load(guildId), command.userId())));
    }

    private void joinGuild(Command command, GuildContext ctx, JsonNode payload) {
        long guildId = ctx.guild().getId();
        Invite invite = invites.findById(text(payload, "inviteCode"))
                .filter(i -> i.getGuildId() == guildId)
                .orElseThrow(() -> CommandException.notFound("Invite"));
        if (!ctx.isMember(command.userId())) {
            GuildMember member = members.save(new GuildMember(guildId, command.userId(), command.username(), clock.instant()));
            directory.addMember(command.userId(), guildId);
            publisher.toGuild(guildId, event(EventType.MEMBER_JOINED, null, guildId, memberView(member)));
            ctx = load(guildId);
        }
        publisher.toUser(command.userId(), event(EventType.GUILD_JOINED, command.nonce(), invite.getGuildId(),
                guildView(ctx, command.userId())));
    }

    private void leaveGuild(Command command, GuildContext ctx) {
        requireMember(ctx, command.userId());
        if (ctx.guild().getOwnerId() == command.userId()) {
            throw CommandException.invalid("The owner cannot leave the guild");
        }
        removeMember(ctx, command.userId(), command.nonce());
    }

    private void kickMember(Command command, GuildContext ctx, JsonNode payload) {
        ctx.require(command.userId(), null, Permission.KICK_MEMBERS);
        long target = payload.path("userId").asLong();
        if (!ctx.isMember(target)) {
            throw CommandException.notFound("Member");
        }
        if (target == ctx.guild().getOwnerId() || target == command.userId()) {
            throw CommandException.forbidden();
        }
        removeMember(ctx, target, null);
    }

    private void removeMember(GuildContext ctx, long userId, String nonce) {
        long guildId = ctx.guild().getId();
        voiceInvalidations.append(guildId, null, userId, "MEMBER_REMOVED", clock.instant());
        members.findByGuildIdAndUserId(guildId, userId).ifPresent(members::delete);
        aclEntries.deleteByGuildIdAndSubjectTypeAndSubjectId(guildId, SubjectType.USER, userId);
        directory.removeMember(userId, guildId);
        publisher.toUser(userId, event(EventType.GUILD_LEFT, nonce, guildId, Map.of("guildId", guildId)));
        publisher.toGuild(guildId, event(EventType.MEMBER_LEFT, null, guildId, Map.of("userId", userId)));
    }

    private void fetchGuild(Command command, GuildContext ctx) {
        requireMember(ctx, command.userId());
        publisher.toUser(command.userId(), event(EventType.GUILD_STATE, command.nonce(), ctx.guild().getId(),
                guildView(ctx, command.userId())));
    }

    private void createInvite(Command command, GuildContext ctx) {
        ctx.require(command.userId(), null, Permission.CREATE_INVITE);
        StringBuilder code = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            code.append(INVITE_ALPHABET.charAt(random.nextInt(INVITE_ALPHABET.length())));
        }
        Invite invite = invites.save(new Invite(code.toString(), ctx.guild().getId(), command.userId(), clock.instant()));
        directory.registerInvite(invite.getCode(), invite.getGuildId());
        publisher.toUser(command.userId(), event(EventType.INVITE_CREATED, command.nonce(), invite.getGuildId(),
                Map.of("code", invite.getCode())));
    }

    private void createChannel(Command command, GuildContext ctx, JsonNode payload) {
        ctx.require(command.userId(), null, Permission.MANAGE_CHANNELS);
        String name = requireName(payload, "name");
        ChannelType type;
        try {
            type = ChannelType.valueOf(payload.path("type").asText("TEXT"));
        } catch (IllegalArgumentException e) {
            throw CommandException.invalid("Unknown channel type");
        }
        long guildId = ctx.guild().getId();
        Channel channel = channels.save(new Channel(guildId, name, type, (int) channels.countByGuildId(guildId), clock.instant()));
        publishToViewers(ctx, channel.getId(), event(EventType.CHANNEL_CREATED, null, guildId, channelView(channel, null)));
    }

    private void sendMessage(Command command, GuildContext ctx, JsonNode payload) {
        Channel channel = channel(ctx, payload.path("channelId").asLong());
        ctx.require(command.userId(), channel.getId(), Permission.SEND_MESSAGES);
        if (channel.getType() != ChannelType.TEXT) {
            throw CommandException.invalid("Messages can only be sent to text channels");
        }
        String content = text(payload, "content").strip();
        if (content.isEmpty() || content.length() > MAX_MESSAGE_LENGTH) {
            throw CommandException.invalid("Message must be 1-" + MAX_MESSAGE_LENGTH + " characters");
        }
        long guildId = ctx.guild().getId();
        Message message = messages.save(new Message(guildId, channel.getId(), command.userId(), command.username(),
                content, clock.instant()));
        publishToViewers(ctx, channel.getId(), event(EventType.MESSAGE_CREATED, null, guildId, messageView(message)));

        List<Long> viewers = ctx.viewers(channel.getId());
        Set<Long> mentioned = MentionParser.parse(content);
        List<Long> notify = mentioned.stream()
                .filter(id -> id != command.userId() && viewers.contains(id))
                .toList();
        if (!notify.isEmpty()) {
            String excerpt = content.length() > 140 ? content.substring(0, 140) + "…" : content;
            publisher.mention(new MentionNotification(guildId, ctx.guild().getName(), channel.getId(), channel.getName(),
                    message.getId(), command.userId(), command.username(), excerpt, notify));
        }
    }

    private void fetchMessages(Command command, GuildContext ctx, JsonNode payload) {
        Channel channel = channel(ctx, payload.path("channelId").asLong());
        ctx.require(command.userId(), channel.getId(), Permission.READ_HISTORY);
        int limit = Math.clamp(payload.path("limit").asInt(50), 1, 100);
        PageRequest page = PageRequest.of(0, limit);
        List<Message> found = payload.hasNonNull("before")
                ? messages.findByChannelIdAndIdLessThanOrderByIdDesc(channel.getId(), payload.get("before").asLong(), page)
                : messages.findByChannelIdOrderByIdDesc(channel.getId(), page);
        List<Map<String, Object>> views = new ArrayList<>(found.stream().map(this::messageView).toList());
        Collections.reverse(views);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("channelId", channel.getId());
        body.put("messages", views);
        publisher.toUser(command.userId(), event(EventType.MESSAGES, command.nonce(), ctx.guild().getId(), body));
    }

    private void setAcl(Command command, GuildContext ctx, JsonNode payload) {
        ctx.require(command.userId(), null, Permission.MANAGE_ACL);
        long guildId = ctx.guild().getId();
        Long channelId = payload.hasNonNull("channelId") ? channel(ctx, payload.get("channelId").asLong()).getId() : null;
        SubjectType subjectType;
        PermissionSet allow;
        PermissionSet deny;
        try {
            subjectType = SubjectType.valueOf(text(payload, "subjectType"));
            allow = PermissionSet.fromNames(names(payload.path("allow")));
            deny = PermissionSet.fromNames(names(payload.path("deny")));
        } catch (IllegalArgumentException e) {
            throw CommandException.invalid("Unknown subject type or permission");
        }
        long subjectId = subjectType == SubjectType.USER ? payload.path("subjectId").asLong() : 0L;
        if (subjectType == SubjectType.USER && !ctx.isMember(subjectId)) {
            throw CommandException.notFound("Member");
        }
        Optional<AclEntryEntity> existing = aclEntries.findEntry(guildId, channelId, subjectType, subjectId);
        // Prevent privilege escalation: every bit this edit adds or removes (in allow or deny) must be one the
        // caller holds in the same scope, so lifting a deny or revoking a grant needs that permission too.
        PermissionSet own = ctx.permissions(command.userId(), channelId);
        AclEntry previous = existing.map(AclEntryEntity::toEntry).orElse(null);
        long oldAllow = previous == null ? 0L : previous.allow().bits();
        long oldDeny = previous == null ? 0L : previous.deny().bits();
        PermissionSet changed = new PermissionSet((oldAllow ^ allow.bits()) | (oldDeny ^ deny.bits()));
        if (!changed.minus(own).isEmpty()) {
            throw CommandException.forbidden();
        }
        if (allow.isEmpty() && deny.isEmpty()) {
            existing.ifPresent(aclEntries::delete);
        } else {
            AclEntryEntity entry = existing.orElseGet(() -> new AclEntryEntity(guildId, channelId, subjectType, subjectId));
            entry.set(allow, deny);
            aclEntries.save(entry);
        }
        voiceInvalidations.append(guildId, channelId,
                subjectType == SubjectType.USER ? subjectId : null, "ACL_CHANGED", clock.instant());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("channelId", channelId);
        body.put("subjectType", subjectType);
        body.put("subjectId", subjectId);
        publisher.toGuild(guildId, event(EventType.ACL_UPDATED, null, guildId, body));
    }

    private void updatePage(Command command, GuildContext ctx, JsonNode payload) {
        ctx.require(command.userId(), null, Permission.MANAGE_PAGE);
        long guildId = ctx.guild().getId();
        String title = requireName(payload, "title");
        String tagline = payload.path("tagline").asText("").strip();
        String description = payload.path("description").asText("").strip();
        String accent = payload.path("accentColor").asText(GuildPageRules.DEFAULT_ACCENT);
        String banner = payload.path("bannerUrl").asText("").strip();
        String inviteCode = payload.path("inviteCode").asText("").strip();
        if (tagline.length() > GuildPageRules.MAX_TAGLINE || description.length() > GuildPageRules.MAX_DESCRIPTION) {
            throw CommandException.invalid("Tagline or description too long");
        }
        if (!GuildPageRules.isValidAccentColor(accent)) {
            throw CommandException.invalid("Accent color must be #rrggbb");
        }
        if (!banner.isEmpty() && !GuildPageRules.isValidBannerUrl(banner)) {
            throw CommandException.invalid("Banner must be an https URL");
        }
        if (!inviteCode.isEmpty() && invites.findById(inviteCode).filter(i -> i.getGuildId() == guildId).isEmpty()) {
            throw CommandException.notFound("Invite");
        }
        GuildPage page = pages.findById(guildId)
                .orElseGet(() -> new GuildPage(guildId, title, GuildPageRules.DEFAULT_ACCENT, clock.instant()));
        page.update(title, tagline, description, accent, banner.isEmpty() ? null : banner,
                inviteCode.isEmpty() ? null : inviteCode, payload.path("published").asBoolean(false), clock.instant());
        pages.save(page);
        publisher.toUser(command.userId(), event(EventType.PAGE_UPDATED, command.nonce(), guildId, pageView(page)));
    }

    // ---- helpers ------------------------------------------------------------------------------------------

    private GuildContext load(Long guildId) {
        if (guildId == null) {
            throw CommandException.invalid("Missing guildId");
        }
        Guild guild = guilds.findById(guildId).orElseThrow(() -> CommandException.notFound("Guild"));
        if (guild.getShardId() != shard.id()) {
            throw new CommandException("WRONG_SHARD", "Guild is owned by another shard");
        }
        List<AclEntry> acl = aclEntries.findByGuildId(guildId).stream().map(AclEntryEntity::toEntry).toList();
        return new GuildContext(guild, members.findByGuildId(guildId), acl);
    }

    private static void requireMember(GuildContext ctx, long userId) {
        if (!ctx.isMember(userId)) {
            throw CommandException.forbidden();
        }
    }

    private Channel channel(GuildContext ctx, long channelId) {
        return channels.findById(channelId)
                .filter(c -> c.getGuildId() == ctx.guild().getId())
                .orElseThrow(() -> CommandException.notFound("Channel"));
    }

    /** Publishes once to the whole guild when everyone can see the channel, otherwise only to those who can. */
    private void publishToViewers(GuildContext ctx, long channelId, Event event) {
        List<Long> viewers = ctx.viewers(channelId);
        if (viewers.size() == ctx.members().size()) {
            publisher.toGuild(ctx.guild().getId(), event);
        } else {
            viewers.forEach(userId -> publisher.toUser(userId, event));
        }
    }

    private Event event(EventType type, String nonce, Long guildId, Object payload) {
        return new Event(type, nonce, guildId, mapper.valueToTree(payload));
    }

    private static String text(JsonNode payload, String field) {
        JsonNode node = payload.get(field);
        if (node == null || !node.isTextual()) {
            throw CommandException.invalid("Missing " + field);
        }
        return node.asText();
    }

    private static String requireName(JsonNode payload, String field) {
        String value = text(payload, field).strip();
        if (value.isEmpty() || value.length() > MAX_NAME_LENGTH) {
            throw CommandException.invalid(field + " must be 1-" + MAX_NAME_LENGTH + " characters");
        }
        return value;
    }

    private static List<String> names(JsonNode array) {
        List<String> names = new ArrayList<>();
        array.forEach(n -> names.add(n.asText()));
        return names;
    }

    private Map<String, Object> guildView(GuildContext ctx, long userId) {
        Guild guild = ctx.guild();
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", guild.getId());
        view.put("name", guild.getName());
        view.put("ownerId", guild.getOwnerId());
        view.put("shardId", guild.getShardId());
        view.put("permissions", ctx.permissions(userId, null).names());
        view.put("channels", channels.findByGuildIdOrderByPositionAsc(guild.getId()).stream()
                .filter(c -> ctx.permissions(userId, c.getId()).contains(Permission.VIEW_CHANNEL))
                .map(c -> channelView(c, ctx.permissions(userId, c.getId())))
                .toList());
        view.put("members", ctx.members().stream().map(this::memberView).toList());
        return view;
    }

    private Map<String, Object> channelView(Channel channel, PermissionSet permissions) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", channel.getId());
        view.put("name", channel.getName());
        view.put("type", channel.getType());
        view.put("position", channel.getPosition());
        if (permissions != null) {
            view.put("permissions", permissions.names());
        }
        return view;
    }

    private Map<String, Object> memberView(GuildMember member) {
        return Map.of("userId", member.getUserId(), "username", member.getUsername());
    }

    private Map<String, Object> messageView(Message message) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", message.getId());
        view.put("channelId", message.getChannelId());
        view.put("authorId", message.getAuthorId());
        view.put("authorName", message.getAuthorName());
        view.put("content", message.getContent());
        view.put("createdAt", message.getCreatedAt().toString());
        return view;
    }

    private Map<String, Object> pageView(GuildPage page) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("title", page.getTitle());
        view.put("tagline", page.getTagline());
        view.put("description", page.getDescription());
        view.put("accentColor", page.getAccentColor());
        view.put("bannerUrl", page.getBannerUrl());
        view.put("inviteCode", page.getInviteCode());
        view.put("published", page.isPublished());
        return view;
    }
}
