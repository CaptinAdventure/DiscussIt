package com.discussit.chat.service;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts {@code <@userId>} mentions from message content.
 */
public final class MentionParser {

    private static final Pattern MENTION = Pattern.compile("<@(\\d{1,18})>");
    private static final int MAX_MENTIONS = 50;

    private MentionParser() {
    }

    public static Set<Long> parse(String content) {
        Set<Long> ids = new LinkedHashSet<>();
        Matcher matcher = MENTION.matcher(content);
        while (matcher.find() && ids.size() < MAX_MENTIONS) {
            ids.add(Long.parseLong(matcher.group(1)));
        }
        return ids;
    }
}
