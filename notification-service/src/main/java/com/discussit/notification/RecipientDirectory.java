package com.discussit.notification;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Read-only access to the users table owned by auth-service.
 */
@Component
public class RecipientDirectory {

    private final JdbcTemplate jdbc;

    public RecipientDirectory(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Recipient> find(long userId) {
        return jdbc.query("SELECT id, username, email, email_notifications FROM users WHERE id = ?",
                (rs, i) -> new Recipient(rs.getLong("id"), rs.getString("username"), rs.getString("email"),
                        rs.getBoolean("email_notifications")),
                userId).stream().findFirst();
    }
}
