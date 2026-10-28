package com.discussit.common.page;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GuildPageRulesTest {

    @Test
    void accentColor() {
        assertThat(GuildPageRules.isValidAccentColor("#a1B2c3")).isTrue();
        assertThat(GuildPageRules.accentColorOrDefault("red;background:url(x)")).isEqualTo(GuildPageRules.DEFAULT_ACCENT);
        assertThat(GuildPageRules.accentColorOrDefault(null)).isEqualTo(GuildPageRules.DEFAULT_ACCENT);
    }

    @Test
    void bannerUrlMustBeHttps() {
        assertThat(GuildPageRules.isValidBannerUrl("https://cdn.example.com/banner.png")).isTrue();
        assertThat(GuildPageRules.isValidBannerUrl("http://cdn.example.com/banner.png")).isFalse();
        assertThat(GuildPageRules.isValidBannerUrl("javascript:alert(1)")).isFalse();
        assertThat(GuildPageRules.bannerUrlOrNull("not a url")).isNull();
    }
}
