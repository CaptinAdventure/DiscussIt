package com.discussit.common.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import java.security.interfaces.RSAPrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

/**
 * Issues RS256 signed access tokens. Only the auth-service holds the private key.
 */
public class JwtIssuer {

    private final RSASSASigner signer;
    private final String issuer;
    private final Duration ttl;
    private final Clock clock;

    public JwtIssuer(RSAPrivateKey privateKey, String issuer, Duration ttl) {
        this(privateKey, issuer, ttl, Clock.systemUTC());
    }

    public JwtIssuer(RSAPrivateKey privateKey, String issuer, Duration ttl, Clock clock) {
        this.signer = new RSASSASigner(privateKey);
        this.issuer = issuer;
        this.ttl = ttl;
        this.clock = clock;
    }

    public String issue(AuthenticatedUser user) {
        Instant now = clock.instant();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience(JwtVerifier.AUDIENCE)
                .subject(Long.toString(user.userId()))
                .claim(JwtVerifier.USERNAME_CLAIM, user.username())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plus(ttl)))
                .jwtID(UUID.randomUUID().toString())
                .build();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).build(), claims);
        try {
            jwt.sign(signer);
        } catch (JOSEException e) {
            throw new IllegalStateException("Unable to sign token", e);
        }
        return jwt.serialize();
    }

    public Duration ttl() {
        return ttl;
    }
}
