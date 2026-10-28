package com.discussit.chat.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "invites")
public class Invite {

    @Id
    private String code;

    @Column(name = "guild_id", nullable = false)
    private long guildId;

    @Column(name = "created_by", nullable = false)
    private long createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Invite() {
    }

    public Invite(String code, long guildId, long createdBy, Instant createdAt) {
        this.code = code;
        this.guildId = guildId;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
    }

    public String getCode() {
        return code;
    }

    public long getGuildId() {
        return guildId;
    }
}
