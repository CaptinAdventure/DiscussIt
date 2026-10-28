package com.discussit.notification;

import com.discussit.common.messaging.MentionNotification;
import com.discussit.common.messaging.RedisKeys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Sends plain-text email for mentions, at most one per user per throttle window.
 * When no SMTP server is configured ({@code spring.mail.host}) emails are only logged.
 */
@Component
public class EmailNotificationSender {

    private static final Logger log = LoggerFactory.getLogger(EmailNotificationSender.class);

    private final ObjectProvider<JavaMailSender> mailSender;
    private final StringRedisTemplate redis;
    private final String from;
    private final String appUrl;
    private final Duration throttle;
    private final boolean mailConfigured;

    public EmailNotificationSender(ObjectProvider<JavaMailSender> mailSender, StringRedisTemplate redis,
                                   @Value("${discussit.notifications.from}") String from,
                                   @Value("${discussit.notifications.app-url}") String appUrl,
                                   @Value("${discussit.notifications.email-throttle}") Duration throttle,
                                   @Value("${spring.mail.host:}") String mailHost) {
        this.mailSender = mailSender;
        this.redis = redis;
        this.from = from;
        this.appUrl = appUrl;
        this.throttle = throttle;
        this.mailConfigured = !mailHost.isBlank();
    }

    /**
     * @return whether an email was sent (false when throttled or mail is not configured)
     */
    public boolean send(Recipient recipient, MentionNotification mention) {
        Boolean first = redis.opsForValue().setIfAbsent(RedisKeys.emailThrottle(recipient.userId()), "1", throttle);
        if (!Boolean.TRUE.equals(first)) {
            return false;
        }
        SimpleMailMessage mail = new SimpleMailMessage();
        mail.setFrom(from);
        mail.setTo(recipient.email());
        mail.setSubject(oneLine(mention.authorName() + " mentioned you in " + mention.guildName()));
        mail.setText("Hi " + recipient.username() + ",\n\n"
                + mention.authorName() + " mentioned you in #" + oneLine(mention.channelName())
                + " (" + oneLine(mention.guildName()) + "):\n\n"
                + "  " + mention.excerpt() + "\n\n"
                + "Open DiscussIt: " + appUrl + "\n\n"
                + "You can turn off email notifications in your settings.\n");
        JavaMailSender sender = mailConfigured ? mailSender.getIfAvailable() : null;
        if (sender == null) {
            log.info("Mail not configured; would email user {} about message {}", recipient.userId(), mention.messageId());
            return false;
        }
        try {
            sender.send(mail);
            return true;
        } catch (MailException e) {
            log.warn("Failed to email user {}: {}", recipient.userId(), e.getMessage());
            return false;
        }
    }

    /** Prevents header injection through user-controlled names. */
    static String oneLine(String value) {
        return value == null ? "" : value.replaceAll("[\\r\\n\\t]+", " ").strip();
    }
}
