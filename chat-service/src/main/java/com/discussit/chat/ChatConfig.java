package com.discussit.chat;

import com.discussit.common.messaging.ShardIds;
import com.discussit.common.messaging.Topology;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class ChatConfig {

    @Bean
    ShardIdentity shardIdentity(@Value("${discussit.chat.shard-id:}") String configured) {
        return new ShardIdentity(ShardIds.resolve(configured, System.getenv("HOSTNAME")));
    }

    @Bean
    MessageConverter messageConverter(ObjectMapper objectMapper) {
        Jackson2JsonMessageConverter converter = new Jackson2JsonMessageConverter(objectMapper);
        converter.setAlwaysConvertToInferredType(true);
        return converter;
    }

    @Bean
    DirectExchange commandsExchange() {
        return new DirectExchange(Topology.COMMANDS_EXCHANGE);
    }

    @Bean
    TopicExchange eventsExchange() {
        return new TopicExchange(Topology.EVENTS_EXCHANGE);
    }

    /** Shared by every chat-service pod: whoever takes a CREATE_GUILD command becomes the guild's owner shard. */
    @Bean
    Queue placementQueue() {
        return QueueBuilder.durable(Topology.PLACEMENT_QUEUE).build();
    }

    /** Durable per-shard queue; single active consumer keeps per-guild ordering even during pod hand-over. */
    @Bean
    Queue shardQueue(ShardIdentity shard) {
        return QueueBuilder.durable(Topology.shardQueue(shard.id())).singleActiveConsumer().build();
    }

    @Bean
    Binding placementBinding(Queue placementQueue, DirectExchange commandsExchange) {
        return BindingBuilder.bind(placementQueue).to(commandsExchange).with(Topology.PLACEMENT_KEY);
    }

    @Bean
    Binding shardBinding(Queue shardQueue, DirectExchange commandsExchange, ShardIdentity shard) {
        return BindingBuilder.bind(shardQueue).to(commandsExchange).with(Topology.shardKey(shard.id()));
    }

    @Bean
    DirectExchange mediaInternalExchange() {
        return new DirectExchange(Topology.MEDIA_INTERNAL_EXCHANGE);
    }

    @Bean
    Queue mediaInvalidationQueue() {
        return QueueBuilder.durable(Topology.MEDIA_INVALIDATION_QUEUE).build();
    }

    @Bean
    Binding mediaInvalidationBinding(Queue mediaInvalidationQueue, DirectExchange mediaInternalExchange) {
        return BindingBuilder.bind(mediaInvalidationQueue).to(mediaInternalExchange)
                .with(Topology.MEDIA_INVALIDATION_KEY);
    }
}
