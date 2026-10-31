package com.discussit.chat.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
public class VoiceAccessInvalidationOutbox {
    public record Pending(UUID eventId, long guildId, Long channelId, Long userId, String reason, int attempts) {
        com.discussit.common.messaging.VoiceAccessInvalidation event() {
            return new com.discussit.common.messaging.VoiceAccessInvalidation(eventId, guildId, channelId, userId,
                    reason);
        }
    }

    private final JdbcTemplate jdbc;

    public VoiceAccessInvalidationOutbox(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void append(long guildId, Long channelId, Long userId, String reason, Instant now) {
        jdbc.update("""
                INSERT INTO voice_access_outbox
                    (event_id, guild_id, channel_id, user_id, reason, created_at, next_attempt_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), guildId, channelId, userId, reason,
                Timestamp.from(now), Timestamp.from(now));
    }

    public List<Pending> due(Instant now) {
        return jdbc.query("""
                SELECT event_id, guild_id, channel_id, user_id, reason, attempts
                FROM voice_access_outbox WHERE published_at IS NULL AND next_attempt_at <= ?
                ORDER BY created_at LIMIT 100
                """, (rs, row) -> new Pending(rs.getObject("event_id", UUID.class), rs.getLong("guild_id"),
                (Long) rs.getObject("channel_id"), (Long) rs.getObject("user_id"), rs.getString("reason"),
                rs.getInt("attempts")), Timestamp.from(now));
    }

    public void published(UUID eventId, Instant now) {
        jdbc.update("UPDATE voice_access_outbox SET published_at = ? WHERE event_id = ? AND published_at IS NULL",
                Timestamp.from(now), eventId);
    }

    public void retry(UUID eventId, int attempts, Instant nextAttempt) {
        jdbc.update("""
                UPDATE voice_access_outbox SET attempts = ?, next_attempt_at = ?
                WHERE event_id = ? AND published_at IS NULL
                """, attempts + 1, Timestamp.from(nextAttempt), eventId);
    }
}
