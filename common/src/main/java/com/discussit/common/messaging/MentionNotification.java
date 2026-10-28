package com.discussit.common.messaging;

import java.util.List;

/**
 * Published by chat-service whenever a message mentions users; the notification-service decides who is offline.
 */
public record MentionNotification(long guildId, String guildName, long channelId, String channelName,
                                  long messageId, long authorId, String authorName, String excerpt,
                                  List<Long> mentionedUserIds) {
}
