package com.discussit.chat.service;

import com.discussit.common.messaging.Topology;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

@Component
public class VoiceAccessInvalidationRelay {
    private final VoiceAccessInvalidationOutbox outbox;
    private final RabbitTemplate rabbit;
    private final Clock clock = Clock.systemUTC();

    public VoiceAccessInvalidationRelay(VoiceAccessInvalidationOutbox outbox, RabbitTemplate rabbit) {
        this.outbox = outbox;
        this.rabbit = rabbit;
    }

    @Scheduled(fixedDelay = 1_000)
    public void publishPending() {
        for (VoiceAccessInvalidationOutbox.Pending pending : outbox.due(clock.instant())) {
            try {
                CorrelationData confirmation = new CorrelationData(pending.eventId().toString());
                rabbit.convertAndSend(Topology.MEDIA_INTERNAL_EXCHANGE, Topology.MEDIA_INVALIDATION_KEY,
                        pending.event(), message -> {
                            message.getMessageProperties().setDeliveryMode(MessageDeliveryMode.PERSISTENT);
                            return message;
                        }, confirmation);
                CorrelationData.Confirm result = confirmation.getFuture().get(5, TimeUnit.SECONDS);
                if (!result.isAck() || confirmation.getReturned() != null) {
                    throw new IllegalStateException("Media invalidation was not routed");
                }
                outbox.published(pending.eventId(), clock.instant());
            } catch (Exception e) {
                long delay = Math.min(60, 1L << Math.min(pending.attempts(), 6));
                outbox.retry(pending.eventId(), pending.attempts(), clock.instant().plusSeconds(delay));
            }
        }
    }
}
