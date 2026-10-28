package com.discussit.pages;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.sql.Timestamp;
import java.time.Instant;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PageControllerTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM guilds");
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO guilds (id, name, owner_id, shard_id, created_at) VALUES (1, 'Rust', 1, 0, ?), (2, 'Hidden', 1, 0, ?)", now, now);
        jdbc.update("INSERT INTO guild_members (guild_id, user_id, username, joined_at) VALUES (1, 1, 'a', ?), (1, 2, 'b', ?)", now, now);
        jdbc.update("""
                INSERT INTO guild_pages (guild_id, title, tagline, description, accent_color, banner_url, invite_code, published, updated_at)
                VALUES (1, '<script>alert(1)</script>', 'Crabs', 'First paragraph.

                Second paragraph.', 'red;}x{', 'https://cdn.example.com/b.png', 'Abc123', TRUE, ?),
                       (2, 'Secret', '', '', '#000000', NULL, NULL, FALSE, ?)
                """, now, now);
    }

    @Test
    void rendersPublishedPageSafely() throws Exception {
        mvc.perform(get("/g/1"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Security-Policy", PageController.CSP))
                .andExpect(content().string(allOf(
                        containsString("&lt;script&gt;alert(1)&lt;/script&gt;"),
                        not(containsString("<script>")),
                        containsString("--accent:#5865f2"),
                        not(containsString("red;}x{")),
                        containsString("https://cdn.example.com/b.png"),
                        containsString("2 members"),
                        containsString("<p>Second paragraph.</p>"),
                        containsString("http://localhost:8080/#invite=Abc123"))));
    }

    @Test
    void unpublishedAndMissingPagesAre404() throws Exception {
        mvc.perform(get("/g/2")).andExpect(status().isNotFound());
        mvc.perform(get("/g/999")).andExpect(status().isNotFound());
    }

    @Test
    void servesStylesheetUnderIngressRoutedPrefix() throws Exception {
        mvc.perform(get("/pages-static/pages.css")).andExpect(status().isOk());
    }
}
