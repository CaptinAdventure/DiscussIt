package com.discussit.chat.service;

import com.discussit.chat.ShardIdentity;
import com.discussit.chat.domain.Guild;
import com.discussit.chat.domain.GuildMemberRepository;
import com.discussit.chat.domain.GuildRepository;
import com.discussit.chat.domain.InviteRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Re-publishes this shard's guilds to the Redis directory on start-up, so a flushed or new Redis instance
 * is repopulated from the database (the source of truth).
 */
@Component
class DirectoryWarmup {

    private static final Logger log = LoggerFactory.getLogger(DirectoryWarmup.class);

    private final GuildRepository guilds;
    private final GuildMemberRepository members;
    private final InviteRepository invites;
    private final GuildDirectory directory;
    private final ShardIdentity shard;

    DirectoryWarmup(GuildRepository guilds, GuildMemberRepository members, InviteRepository invites,
                    GuildDirectory directory, ShardIdentity shard) {
        this.guilds = guilds;
        this.members = members;
        this.invites = invites;
        this.directory = directory;
        this.shard = shard;
    }

    @EventListener(ApplicationReadyEvent.class)
    void warmUp() {
        var owned = guilds.findByShardId(shard.id());
        for (Guild guild : owned) {
            long guildId = guild.getId();
            directory.registerGuild(guildId, shard.id());
            members.findByGuildId(guildId).forEach(m -> directory.addMember(m.getUserId(), guildId));
            invites.findByGuildId(guildId).forEach(i -> directory.registerInvite(i.getCode(), guildId));
        }
        log.info("Shard {} owns {} guild(s)", shard.id(), owned.size());
    }
}
