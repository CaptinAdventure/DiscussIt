package com.discussit.chat.service;

import com.discussit.common.messaging.Event;
import com.discussit.common.messaging.MentionNotification;
import com.discussit.common.messaging.Topology;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

@Component
public class EventPublisher {

    private final RabbitTemplate rabbit;

    public EventPublisher(RabbitTemplate rabbit) {
        this.rabbit = rabbit;
    }

    public void toUser(long userId, Event event) {
        AfterCommit.run(() -> rabbit.convertAndSend(Topology.EVENTS_EXCHANGE, Topology.userKey(userId), event));
    }

    public void toGuild(long guildId, Event event) {
        AfterCommit.run(() -> rabbit.convertAndSend(Topology.EVENTS_EXCHANGE, Topology.guildKey(guildId), event));
    }

    public void mention(MentionNotification notification) {
        AfterCommit.run(() -> rabbit.convertAndSend(Topology.EVENTS_EXCHANGE, Topology.NOTIFY_MENTION_KEY, notification));
    }
}
