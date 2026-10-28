package com.discussit.pages;

import com.discussit.common.page.GuildPageRules;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * View model of a published guild page. Values are re-validated here so a bad row can never inject styles or URLs.
 */
public record PublicPage(long guildId, String guildName, String title, String tagline, String description,
                         String accentColor, String bannerUrl, String inviteCode, long memberCount) {

    private static final Pattern INVITE = Pattern.compile("^[A-Za-z0-9]{1,16}$");

    public PublicPage {
        accentColor = GuildPageRules.accentColorOrDefault(accentColor);
        bannerUrl = GuildPageRules.bannerUrlOrNull(bannerUrl);
        inviteCode = inviteCode != null && INVITE.matcher(inviteCode).matches() ? inviteCode : null;
        tagline = tagline == null ? "" : tagline;
        description = description == null ? "" : description;
    }

    /** Description split into paragraphs on blank lines; rendered as escaped text. */
    public List<String> paragraphs() {
        return Arrays.stream(description.split("\\R\\s*\\R"))
                .map(String::strip)
                .filter(p -> !p.isEmpty())
                .toList();
    }
}
