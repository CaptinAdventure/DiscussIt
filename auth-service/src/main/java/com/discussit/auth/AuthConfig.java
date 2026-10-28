package com.discussit.auth;

import com.discussit.common.security.JwtIssuer;
import com.discussit.common.security.JwtKeys;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

@Configuration
class AuthConfig {

    @Bean
    JwtIssuer jwtIssuer(JwtProperties properties) {
        return new JwtIssuer(JwtKeys.parsePrivateKey(properties.privateKey()), properties.issuer(), properties.ttl());
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
