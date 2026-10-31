package com.discussit.media;

import com.discussit.common.acl.AclEntry;
import com.discussit.common.acl.AclEvaluator;
import com.discussit.common.acl.PermissionSet;
import com.discussit.common.acl.SubjectType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.List;

/**
 * Read-only view of guild membership and ACLs (owned by chat-service) for authorizing voice access.
 */
@Component
public class VoiceChannelAccess {

    public record VoiceChannel(long channelId, long guildId, long ownerId, boolean voice,
                               List<Long> members, List<AclEntry> acl) {

        public PermissionSet permissions(long userId) {
            return AclEvaluator.effective(userId, ownerId, members.contains(userId), acl, channelId);
        }
    }

    private final JdbcTemplate jdbc;

    public VoiceChannelAccess(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<VoiceChannel> find(long channelId) {
        return jdbc.query("""
                        SELECT c.guild_id, c.type, g.owner_id FROM channels c JOIN guilds g ON g.id = c.guild_id
                        WHERE c.id = ?
                        """,
                (rs, i) -> {
                    long guildId = rs.getLong("guild_id");
                    return new VoiceChannel(channelId, guildId, rs.getLong("owner_id"),
                            "VOICE".equals(rs.getString("type")), members(guildId), acl(guildId));
                },
                channelId).stream().findFirst();
    }

    public List<Long> voiceChannelsInGuild(long guildId) {
        return jdbc.queryForList("SELECT id FROM channels WHERE guild_id = ? AND type = 'VOICE'", Long.class, guildId);
    }

    private List<Long> members(long guildId) {
        return jdbc.queryForList("SELECT user_id FROM guild_members WHERE guild_id = ?", Long.class, guildId);
    }

    private List<AclEntry> acl(long guildId) {
        return jdbc.query("SELECT channel_id, subject_type, subject_id, allow_bits, deny_bits FROM acl_entries WHERE guild_id = ?",
                (rs, i) -> {
                    long channel = rs.getLong("channel_id");
                    Long channelId = rs.wasNull() ? null : channel;
                    return new AclEntry(channelId, SubjectType.valueOf(rs.getString("subject_type")),
                            rs.getLong("subject_id"), new PermissionSet(rs.getLong("allow_bits")),
                            new PermissionSet(rs.getLong("deny_bits")));
                },
                guildId);
    }
}
