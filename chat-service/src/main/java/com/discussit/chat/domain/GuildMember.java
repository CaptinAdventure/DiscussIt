package com.discussit.chat.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "guild_members")
public class GuildMember {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "guild_id", nullable = false)
    private long guildId;

    @Column(name = "user_id", nullable = false)
    private long userId;

    @Column(nullable = false)
    private String username;

    @Column(name = "joined_at", nullable = false)
    private Instant joinedAt;

    protected GuildMember() {
    }

    public GuildMember(long guildId, long userId, String username, Instant joinedAt) {
        this.guildId = guildId;
        this.userId = userId;
        this.username = username;
        this.joinedAt = joinedAt;
    }

    public long getGuildId() {
        return guildId;
    }

    public long getUserId() {
        return userId;
    }

    public String getUsername() {
        return username;
    }
}
