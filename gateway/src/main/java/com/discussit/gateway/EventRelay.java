package com.discussit.gateway;

import com.discussit.common.messaging.Event;
import com.discussit.common.messaging.EventType;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * Receives events routed to this pod's queue and pushes them to the connected sessions.
 */
@Component
public class EventRelay {

    private static final Logger log = LoggerFactory.getLogger(EventRelay.class);

    private final SessionRegistry registry;
    private final ObjectMapper mapper;

    public EventRelay(SessionRegistry registry, ObjectMapper mapper) {
        this.registry = registry;
        this.mapper = mapper;
    }

    @RabbitListener(queues = "#{gatewayQueue.name}")
    public void onMessage(Message message) {
        String routingKey = message.getMessageProperties().getReceivedRoutingKey();
        Event event;
        String json;
        try {
            event = mapper.readValue(message.getBody(), Event.class);
            json = mapper.writeValueAsString(event);
        } catch (IOException e) {
            log.warn("Dropping malformed event on {}", routingKey);
            return;
        }
        relay(routingKey, event, json);
    }

    void relay(String routingKey, Event event, String json) {
        if (routingKey.startsWith("user.")) {
            long userId = Long.parseLong(routingKey.substring("user.".length()));
            if (event.type() == EventType.GUILD_JOINED && event.guildId() != null) {
                registry.subscribe(userId, event.guildId());
            }
            registry.sendToUser(userId, json);
            if (event.type() == EventType.GUILD_LEFT && event.guildId() != null) {
                registry.unsubscribe(userId, event.guildId());
            }
        } else if (routingKey.startsWith("guild.")) {
            registry.sendToGuild(Long.parseLong(routingKey.substring("guild.".length())), json);
        }
    }
}
