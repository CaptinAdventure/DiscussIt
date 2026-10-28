package com.discussit.gateway;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * @param nodeId           unique id of this gateway pod (defaults to the pod hostname)
 * @param jwtIssuer        expected token issuer
 * @param jwtPublicKey     PEM encoded RSA public key used to verify tokens
 * @param identifyTimeout  how long a new connection may stay unauthenticated
 * @param allowedOrigins   browser origins allowed to open a WebSocket
 * @param commandsPerSecond sustained command rate per connection
 * @param commandBurst     burst size per connection
 */
@ConfigurationProperties("discussit.gateway")
public record GatewayProperties(String nodeId,
                                @DefaultValue("discussit-auth") String jwtIssuer,
                                String jwtPublicKey,
                                @DefaultValue("10s") Duration identifyTimeout,
                                @DefaultValue("*") List<String> allowedOrigins,
                                @DefaultValue("5") int commandsPerSecond,
                                @DefaultValue("20") int commandBurst) {

    public GatewayProperties {
        if (nodeId == null || nodeId.isBlank()) {
            String host = System.getenv("HOSTNAME");
            nodeId = host != null && !host.isBlank() ? host : UUID.randomUUID().toString();
        }
    }
}
