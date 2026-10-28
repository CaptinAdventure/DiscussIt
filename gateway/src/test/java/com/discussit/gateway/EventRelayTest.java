package com.discussit.gateway;

import com.discussit.common.messaging.Event;
import com.discussit.common.messaging.EventType;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class EventRelayTest {

    private final SessionRegistry registry = mock(SessionRegistry.class);
    private final EventRelay relay = new EventRelay(registry, new ObjectMapper());

    @Test
    void guildEventsGoToGuildSubscribers() {
        relay.relay("guild.5", new Event(EventType.MESSAGE_CREATED, null, 5L, null), "{}");

        verify(registry).sendToGuild(5, "{}");
    }

    @Test
    void joiningSubscribesBeforeDeliveringAndLeavingUnsubscribesAfter() {
        relay.relay("user.1", new Event(EventType.GUILD_JOINED, null, 5L, null), "j");
        relay.relay("user.1", new Event(EventType.GUILD_LEFT, null, 5L, null), "l");

        InOrder order = inOrder(registry);
        order.verify(registry).subscribe(1, 5);
        order.verify(registry).sendToUser(1, "j");
        order.verify(registry).sendToUser(1, "l");
        order.verify(registry).unsubscribe(1, 5);
    }
}
