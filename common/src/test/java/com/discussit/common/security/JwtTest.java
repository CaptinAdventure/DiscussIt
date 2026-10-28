package com.discussit.common.security;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtTest {

    private static final KeyPair KEYS = JwtKeys.generate();
    private static final String ISSUER = "discussit-auth";

    private final RSAPrivateKey privateKey = (RSAPrivateKey) KEYS.getPrivate();
    private final RSAPublicKey publicKey = (RSAPublicKey) KEYS.getPublic();

    @Test
    void issuedTokenVerifies() {
        String token = new JwtIssuer(privateKey, ISSUER, Duration.ofHours(1)).issue(new AuthenticatedUser(42, "alice"));

        AuthenticatedUser user = new JwtVerifier(publicKey, ISSUER).verify(token);

        assertThat(user).isEqualTo(new AuthenticatedUser(42, "alice"));
    }

    @Test
    void pemRoundTrip() {
        RSAPublicKey pub = JwtKeys.parsePublicKey(JwtKeys.toPem(publicKey));
        RSAPrivateKey priv = JwtKeys.parsePrivateKey(JwtKeys.toPem(privateKey));
        String token = new JwtIssuer(priv, ISSUER, Duration.ofMinutes(5)).issue(new AuthenticatedUser(1, "bob"));

        assertThat(new JwtVerifier(pub, ISSUER).verify(token).username()).isEqualTo("bob");
    }

    @Test
    void rejectsExpiredToken() {
        Clock past = Clock.fixed(Instant.now().minus(Duration.ofHours(2)), ZoneOffset.UTC);
        String token = new JwtIssuer(privateKey, ISSUER, Duration.ofMinutes(10), past).issue(new AuthenticatedUser(1, "a"));

        assertThatThrownBy(() -> new JwtVerifier(publicKey, ISSUER).verify(token))
                .isInstanceOf(InvalidTokenException.class)
                .hasMessageContaining("expired");
    }

    @Test
    void rejectsTokenSignedByAnotherKey() {
        KeyPair other = JwtKeys.generate();
        String token = new JwtIssuer((RSAPrivateKey) other.getPrivate(), ISSUER, Duration.ofHours(1))
                .issue(new AuthenticatedUser(1, "mallory"));

        assertThatThrownBy(() -> new JwtVerifier(publicKey, ISSUER).verify(token))
                .isInstanceOf(InvalidTokenException.class);
    }

    @Test
    void rejectsWrongIssuer() {
        String token = new JwtIssuer(privateKey, "someone-else", Duration.ofHours(1)).issue(new AuthenticatedUser(1, "a"));

        assertThatThrownBy(() -> new JwtVerifier(publicKey, ISSUER).verify(token))
                .isInstanceOf(InvalidTokenException.class);
    }

    @Test
    void rejectsUnsignedAndGarbageTokens() {
        JwtVerifier verifier = new JwtVerifier(publicKey, ISSUER);
        Base64.Encoder b64 = Base64.getUrlEncoder().withoutPadding();
        String none = b64.encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8)) + "."
                + b64.encodeToString("{\"sub\":\"1\",\"name\":\"x\",\"iss\":\"discussit-auth\"}".getBytes(StandardCharsets.UTF_8)) + ".";

        assertThatThrownBy(() -> verifier.verify(none)).isInstanceOf(InvalidTokenException.class);
        assertThatThrownBy(() -> verifier.verify("garbage")).isInstanceOf(InvalidTokenException.class);
        assertThatThrownBy(() -> verifier.verify(null)).isInstanceOf(InvalidTokenException.class);
    }
}
