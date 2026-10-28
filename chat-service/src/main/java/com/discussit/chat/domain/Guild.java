package com.discussit.chat.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "guilds")
public class Guild {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    @Column(name = "owner_id", nullable = false)
    private long ownerId;

    /** The chat-service shard that owns (processes all writes for) this guild. */
    @Column(name = "shard_id", nullable = false)
    private int shardId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Guild() {
    }

    public Guild(String name, long ownerId, int shardId, Instant createdAt) {
        this.name = name;
        this.ownerId = ownerId;
        this.shardId = shardId;
        this.createdAt = createdAt;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public long getOwnerId() {
        return ownerId;
    }

    public int getShardId() {
        return shardId;
    }
}
