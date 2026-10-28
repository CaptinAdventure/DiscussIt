package com.discussit.common.page;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Pattern;

/**
 * Validation rules for customizable public guild pages. Applied when a page is saved (chat-service)
 * and again when it is rendered (guild-pages) so a bad row can never inject markup or styles.
 */
public final class GuildPageRules {

    public static final String DEFAULT_ACCENT = "#5865f2";
    public static final int MAX_TITLE = 100;
    public static final int MAX_TAGLINE = 200;
    public static final int MAX_DESCRIPTION = 8000;
    public static final int MAX_BANNER_URL = 500;

    private static final Pattern HEX_COLOR = Pattern.compile("^#[0-9a-fA-F]{6}$");

    private GuildPageRules() {
    }

    public static boolean isValidAccentColor(String color) {
        return color != null && HEX_COLOR.matcher(color).matches();
    }

    public static String accentColorOrDefault(String color) {
        return isValidAccentColor(color) ? color : DEFAULT_ACCENT;
    }

    /** Only absolute https URLs are allowed for banners. */
    public static boolean isValidBannerUrl(String url) {
        if (url == null || url.isBlank() || url.length() > MAX_BANNER_URL) {
            return false;
        }
        try {
            URI uri = new URI(url);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null;
        } catch (URISyntaxException e) {
            return false;
        }
    }

    public static String bannerUrlOrNull(String url) {
        return isValidBannerUrl(url) ? url : null;
    }
}
