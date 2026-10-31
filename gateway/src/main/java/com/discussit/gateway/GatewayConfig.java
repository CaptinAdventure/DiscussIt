package com.discussit.gateway;

import com.discussit.common.messaging.Topology;
import com.discussit.common.security.JwtKeys;
import com.discussit.common.security.JwtVerifier;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
class GatewayConfig {

    private final GatewayProperties properties;

    GatewayConfig(GatewayProperties properties) {
        this.properties = properties;
    }

    @Bean
    JwtVerifier jwtVerifier() {
        return new JwtVerifier(JwtKeys.parsePublicKey(properties.jwtPublicKey()), properties.jwtIssuer());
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

    /** Per-pod queue; bindings are added/removed as users connect and join guilds. */
    @Bean
    Queue gatewayQueue() {
        return new Queue(Topology.gatewayQueue(properties.nodeId()), false, true, true);
    }

    @Bean
    TaskScheduler gatewayScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("gateway-");
        return scheduler;
    }

    @Bean("mediaCommandExecutor")
    TaskExecutor mediaCommandExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(16);
        executor.setQueueCapacity(128);
        executor.setThreadNamePrefix("media-command-");
        executor.initialize();
        return executor;
    }
}
