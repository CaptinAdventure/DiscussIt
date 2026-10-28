package com.discussit.media;

import com.discussit.common.messaging.Topology;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class MediaConfig {

    @Bean
    MessageConverter messageConverter(ObjectMapper objectMapper) {
        Jackson2JsonMessageConverter converter = new Jackson2JsonMessageConverter(objectMapper);
        // The C++ MCU sends plain JSON without Spring type headers.
        converter.setAlwaysConvertToInferredType(true);
        return converter;
    }

    @Bean
    DirectExchange mediaExchange() {
        return new DirectExchange(Topology.MEDIA_EXCHANGE);
    }

    @Bean
    TopicExchange eventsExchange() {
        return new TopicExchange(Topology.EVENTS_EXCHANGE);
    }

    @Bean
    Queue mediaRpcQueue() {
        return QueueBuilder.durable(Topology.MEDIA_RPC_QUEUE).build();
    }

    @Bean
    Binding mediaRpcBinding(Queue mediaRpcQueue, DirectExchange mediaExchange) {
        return BindingBuilder.bind(mediaRpcQueue).to(mediaExchange).with(Topology.MEDIA_RPC_KEY);
    }
}
