package com.discussit.media;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

@ConfigurationProperties("discussit.streaming-server")
public record StreamingServerProperties(String apiBaseUrl, String apiKey, String publicMediaOrigin,
                                        String tenantId, String callbackKeysJson, String callbackCidrs,
                                        String callbackTrustedProxyCidrs,
                                        @DefaultValue("3s") Duration connectTimeout,
                                        @DefaultValue("5s") Duration readTimeout) {
}
