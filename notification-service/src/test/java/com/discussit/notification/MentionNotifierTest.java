package com.discussit.notification;

import com.discussit.common.messaging.MentionNotification;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MentionNotifierTest {

    private final PresenceChecker presence = mock(PresenceChecker.class);
    private final RecipientDirectory recipients = mock(RecipientDirectory.class);
    private final WebNotificationSender web = mock(WebNotificationSender.class);
    private final EmailNotificationSender email = mock(EmailNotificationSender.class);
    private final MentionNotifier notifier = new MentionNotifier(presence, recipients, web, email);

    private final MentionNotification mention = new MentionNotification(1, "Guild", 2, "general", 3, 4, "dave",
            "hi <@10> <@11> <@12>", List.of(10L, 11L, 12L));

    @Test
    void onlyOfflineUsersAreNotifiedAndEmailRespectsPreferences() {
        when(presence.isOnline(10)).thenReturn(true);
        Recipient wantsEmail = new Recipient(11, "erin", "erin@example.com", true);
        when(recipients.find(11)).thenReturn(Optional.of(wantsEmail));
        when(recipients.find(12)).thenReturn(Optional.of(new Recipient(12, "frank", "frank@example.com", false)));

        notifier.onMention(mention);

        verify(web, never()).send(eq(10L), any());
        verify(web).send(11, mention);
        verify(web).send(12, mention);
        verify(email).send(wantsEmail, mention);
        verify(email, never()).send(eq(new Recipient(12, "frank", "frank@example.com", false)), any());
        verify(recipients, never()).find(10);
    }

    @Test
    void unknownUsersStillGetWebNotificationsButNoEmail() {
        when(recipients.find(anyLong())).thenReturn(Optional.empty());

        notifier.onMention(mention);

        verify(web).send(10, mention);
        verify(email, never()).send(any(), any());
    }
}
