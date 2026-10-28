package com.discussit.gateway;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

@Configuration
@EnableWebSocket
class WebSocketConfig implements WebSocketConfigurer {

    static final int MAX_FRAME_BYTES = 16 * 1024;

    private final GatewayProperties properties;
    private final GatewayWebSocketHandler handler;

    WebSocketConfig(GatewayProperties properties, GatewayWebSocketHandler handler) {
        this.properties = properties;
        this.handler = handler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        // Authentication uses a token sent in the first frame (not cookies), so cross-site
        // WebSocket hijacking is not possible; origins can still be restricted per environment.
        registry.addHandler(handler, "/ws").setAllowedOrigins(properties.allowedOrigins().toArray(String[]::new));
    }

    @Bean
    ServletServerContainerFactoryBean webSocketContainer() {
        ServletServerContainerFactoryBean container = new ServletServerContainerFactoryBean();
        container.setMaxTextMessageBufferSize(MAX_FRAME_BYTES);
        container.setMaxSessionIdleTimeout(120_000L);
        return container;
    }
}
