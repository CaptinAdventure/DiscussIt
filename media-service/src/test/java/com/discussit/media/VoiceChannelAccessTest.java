package com.discussit.media;

import com.discussit.common.acl.Permission;
import com.discussit.common.acl.PermissionSet;
import org.flywaydb.core.Flyway;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class VoiceChannelAccessTest {

    private JdbcTemplate jdbc;
    private VoiceChannelAccess access;

    @BeforeEach
    void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:media" + System.nanoTime() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        Flyway.configure().dataSource(ds).load().migrate();
        jdbc = new JdbcTemplate(ds);
        access = new VoiceChannelAccess(jdbc);
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO guilds (id, name, owner_id, shard_id, created_at) VALUES (1, 'G', 10, 0, ?)", now);
        jdbc.update("INSERT INTO guild_members (guild_id, user_id, username, joined_at) VALUES (1, 10, 'owner', ?), (1, 20, 'muted', ?)", now, now);
        jdbc.update("INSERT INTO channels (id, guild_id, name, type, position, created_at) VALUES (5, 1, 'Voice', 'VOICE', 0, ?), (6, 1, 'text', 'TEXT', 1, ?)", now, now);
        jdbc.update("INSERT INTO acl_entries (guild_id, channel_id, subject_type, subject_id, allow_bits, deny_bits) VALUES (1, NULL, 'EVERYONE', 0, ?, 0), (1, 5, 'USER', 20, 0, ?)",
                PermissionSet.DEFAULT_EVERYONE.bits(), PermissionSet.of(Permission.SPEAK).bits());
    }

    @Test
    void loadsChannelMembersAndAcl() {
        VoiceChannelAccess.VoiceChannel channel = access.find(5).orElseThrow();
        assertThat(channel.voice()).isTrue();
        assertThat(channel.guildId()).isEqualTo(1);
        assertThat(channel.members()).containsExactlyInAnyOrder(10L, 20L);
        assertThat(channel.permissions(10)).isEqualTo(PermissionSet.ALL);
        assertThat(channel.permissions(20).contains(Permission.CONNECT_VOICE)).isTrue();
        assertThat(channel.permissions(20).contains(Permission.SPEAK)).isFalse();
        assertThat(channel.permissions(99)).isEqualTo(PermissionSet.NONE);
        assertThat(access.find(6).orElseThrow().voice()).isFalse();
        assertThat(access.find(404)).isEmpty();
    }
}
