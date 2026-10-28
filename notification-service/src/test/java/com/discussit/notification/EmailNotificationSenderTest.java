package com.discussit.notification;

import com.discussit.common.messaging.MentionNotification;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EmailNotificationSenderTest {

    @SuppressWarnings("unchecked")
    private final ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
    private final JavaMailSender mailSender = mock(JavaMailSender.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final Recipient recipient = new Recipient(11, "erin", "erin@example.com", true);
    private final MentionNotification mention = new MentionNotification(1, "Evil\r\nBcc: victim@example.com", 2,
            "general", 3, 4, "dave", "hello", List.of(11L));

    private EmailNotificationSender sender(String host) {
        when(provider.getIfAvailable()).thenReturn(mailSender);
        when(redis.opsForValue()).thenReturn(values);
        return new EmailNotificationSender(provider, redis, "no-reply@example.com", "https://app.example.com",
                Duration.ofMinutes(10), host);
    }

    @Test
    void sendsOnePlainTextEmailPerThrottleWindowWithoutHeaderInjection() {
        EmailNotificationSender sender = sender("smtp.example.com");
        when(values.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true, false);

        assertThat(sender.send(recipient, mention)).isTrue();
        assertThat(sender.send(recipient, mention)).isFalse();

        ArgumentCaptor<SimpleMailMessage> mail = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(mail.capture());
        assertThat(mail.getValue().getSubject()).doesNotContain("\r", "\n");
        assertThat(mail.getValue().getTo()).containsExactly("erin@example.com");
    }

    @Test
    void onlyLogsWhenSmtpIsNotConfigured() {
        EmailNotificationSender sender = sender("");
        when(values.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true);

        assertThat(sender.send(recipient, mention)).isFalse();
        verify(mailSender, never()).send(any(SimpleMailMessage.class));
    }
}
