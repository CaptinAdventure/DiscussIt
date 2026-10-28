package com.discussit.pages;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * Read-only access to guild pages; they are written by the owning chat-service shard.
 */
@Repository
public class PageRepository {

    private final JdbcTemplate jdbc;

    public PageRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<PublicPage> findPublished(long guildId) {
        return jdbc.query("""
                        SELECT g.id, g.name, p.title, p.tagline, p.description, p.accent_color, p.banner_url,
                               p.invite_code,
                               (SELECT COUNT(*) FROM guild_members m WHERE m.guild_id = g.id) AS member_count
                        FROM guild_pages p JOIN guilds g ON g.id = p.guild_id
                        WHERE p.guild_id = ? AND p.published = TRUE
                        """,
                (rs, i) -> new PublicPage(rs.getLong("id"), rs.getString("name"), rs.getString("title"),
                        rs.getString("tagline"), rs.getString("description"), rs.getString("accent_color"),
                        rs.getString("banner_url"), rs.getString("invite_code"), rs.getLong("member_count")),
                guildId).stream().findFirst();
    }
}
