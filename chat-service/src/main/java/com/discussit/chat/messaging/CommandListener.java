package com.discussit.chat.messaging;

import com.discussit.chat.service.CommandException;
import com.discussit.chat.service.CommandHandler;
import com.discussit.chat.service.EventPublisher;
import com.discussit.common.messaging.Command;
import com.discussit.common.messaging.CommandType;
import com.discussit.common.messaging.Event;
import com.discussit.common.messaging.EventType;
import com.discussit.common.messaging.Topology;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Consumes commands forwarded by the gateways. Each shard queue has a single active consumer, so commands for a
 * guild are processed in order. Failures are reported to the user and never requeued.
 */
@Component
class CommandListener {

    private static final Logger log = LoggerFactory.getLogger(CommandListener.class);

    private final CommandHandler handler;
    private final EventPublisher publisher;
    private final ObjectMapper mapper;

    CommandListener(CommandHandler handler, EventPublisher publisher, ObjectMapper mapper) {
        this.handler = handler;
        this.publisher = publisher;
        this.mapper = mapper;
    }

    @RabbitListener(queues = "#{shardQueue.name}")
    void onShardCommand(Command command) {
        process(command);
    }

    @RabbitListener(queues = Topology.PLACEMENT_QUEUE)
    void onPlacementCommand(Command command) {
        if (command.type() != CommandType.CREATE_GUILD) {
            reject(command, "INVALID", "Only CREATE_GUILD may be sent for placement");
            return;
        }
        process(command);
    }

    private void process(Command command) {
        try {
            handler.handle(command);
        } catch (CommandException e) {
            reject(command, e.code(), e.getMessage());
        } catch (RuntimeException e) {
            log.error("Failed to process {} for user {}", command.type(), command.userId(), e);
            reject(command, "INTERNAL", "Something went wrong");
        }
    }

    private void reject(Command command, String code, String message) {
        publisher.toUser(command.userId(), new Event(EventType.ERROR, command.nonce(), command.guildId(),
                mapper.valueToTree(Map.of("code", code, "message", message, "command", String.valueOf(command.type())))));
    }
}
