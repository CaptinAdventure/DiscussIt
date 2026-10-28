package com.discussit.notification;

import com.discussit.common.messaging.MentionNotification;
import com.discussit.common.messaging.Topology;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * Notifies mentioned users who are offline. Online users already received the message over their WebSocket.
 */
@Component
public class MentionNotifier {

    private final PresenceChecker presence;
    private final RecipientDirectory recipients;
    private final WebNotificationSender web;
    private final EmailNotificationSender email;

    public MentionNotifier(PresenceChecker presence, RecipientDirectory recipients, WebNotificationSender web,
                           EmailNotificationSender email) {
        this.presence = presence;
        this.recipients = recipients;
        this.web = web;
        this.email = email;
    }

    @RabbitListener(queues = Topology.NOTIFY_MENTION_QUEUE)
    public void onMention(MentionNotification mention) {
        for (long userId : mention.mentionedUserIds()) {
            if (presence.isOnline(userId)) {
                continue;
            }
            web.send(userId, mention);
            recipients.find(userId)
                    .filter(Recipient::emailNotifications)
                    .ifPresent(recipient -> email.send(recipient, mention));
        }
    }
}
