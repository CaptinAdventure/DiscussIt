package com.discussit.chat.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Customizable public page of a guild. Edited here, rendered by the separate guild-pages deployment.
 */
@Entity
@Table(name = "guild_pages")
public class GuildPage {

    @Id
    @Column(name = "guild_id")
    private Long guildId;

    @Column(nullable = false)
    private String title;

    @Column(nullable = false)
    private String tagline;

    @Column(nullable = false)
    private String description;

    @Column(name = "accent_color", nullable = false)
    private String accentColor;

    @Column(name = "banner_url")
    private String bannerUrl;

    @Column(name = "invite_code")
    private String inviteCode;

    @Column(nullable = false)
    private boolean published;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected GuildPage() {
    }

    public GuildPage(long guildId, String title, String accentColor, Instant updatedAt) {
        this.guildId = guildId;
        this.title = title;
        this.tagline = "";
        this.description = "";
        this.accentColor = accentColor;
        this.updatedAt = updatedAt;
    }

    public void update(String title, String tagline, String description, String accentColor, String bannerUrl,
                       String inviteCode, boolean published, Instant updatedAt) {
        this.title = title;
        this.tagline = tagline;
        this.description = description;
        this.accentColor = accentColor;
        this.bannerUrl = bannerUrl;
        this.inviteCode = inviteCode;
        this.published = published;
        this.updatedAt = updatedAt;
    }

    public Long getGuildId() {
        return guildId;
    }

    public String getTitle() {
        return title;
    }

    public String getTagline() {
        return tagline;
    }

    public String getDescription() {
        return description;
    }

    public String getAccentColor() {
        return accentColor;
    }

    public String getBannerUrl() {
        return bannerUrl;
    }

    public String getInviteCode() {
        return inviteCode;
    }

    public boolean isPublished() {
        return published;
    }
}
