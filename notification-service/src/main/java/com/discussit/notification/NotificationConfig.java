package com.discussit.notification;

import com.discussit.common.messaging.Topology;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class NotificationConfig {

    @Bean
    MessageConverter messageConverter(ObjectMapper objectMapper) {
        Jackson2JsonMessageConverter converter = new Jackson2JsonMessageConverter(objectMapper);
        converter.setAlwaysConvertToInferredType(true);
        return converter;
    }

    @Bean
    TopicExchange eventsExchange() {
        return new TopicExchange(Topology.EVENTS_EXCHANGE);
    }

    @Bean
    Queue mentionQueue() {
        return QueueBuilder.durable(Topology.NOTIFY_MENTION_QUEUE).build();
    }

    @Bean
    Binding mentionBinding(Queue mentionQueue, TopicExchange eventsExchange) {
        return BindingBuilder.bind(mentionQueue).to(eventsExchange).with(Topology.NOTIFY_MENTION_KEY);
    }
}
