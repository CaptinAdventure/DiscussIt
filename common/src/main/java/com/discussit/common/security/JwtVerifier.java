package com.discussit.common.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import java.security.interfaces.RSAPublicKey;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;

/**
 * Validates RS256 access tokens. This is all the WebSocket gateways do for authentication:
 * they only need the public key and never talk to the auth-service.
 */
public class JwtVerifier {

    public static final String AUDIENCE = "discussit";
    public static final String USERNAME_CLAIM = "name";

    private static final Duration CLOCK_SKEW = Duration.ofSeconds(30);

    private final RSASSAVerifier verifier;
    private final String issuer;
    private final Clock clock;

    public JwtVerifier(RSAPublicKey publicKey, String issuer) {
        this(publicKey, issuer, Clock.systemUTC());
    }

    public JwtVerifier(RSAPublicKey publicKey, String issuer, Clock clock) {
        this.verifier = new RSASSAVerifier(publicKey);
        this.issuer = issuer;
        this.clock = clock;
    }

    public AuthenticatedUser verify(String token) {
        if (token == null || token.isBlank()) {
            throw new InvalidTokenException("Missing token");
        }
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!JWSAlgorithm.RS256.equals(jwt.getHeader().getAlgorithm())) {
                throw new InvalidTokenException("Unsupported algorithm");
            }
            if (!jwt.verify(verifier)) {
                throw new InvalidTokenException("Invalid signature");
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            Instant now = clock.instant();
            Date exp = claims.getExpirationTime();
            if (exp == null || exp.toInstant().plus(CLOCK_SKEW).isBefore(now)) {
                throw new InvalidTokenException("Token expired");
            }
            Date nbf = claims.getNotBeforeTime();
            if (nbf != null && nbf.toInstant().minus(CLOCK_SKEW).isAfter(now)) {
                throw new InvalidTokenException("Token not yet valid");
            }
            if (!issuer.equals(claims.getIssuer())) {
                throw new InvalidTokenException("Unexpected issuer");
            }
            if (claims.getAudience() == null || !claims.getAudience().contains(AUDIENCE)) {
                throw new InvalidTokenException("Unexpected audience");
            }
            String username = claims.getStringClaim(USERNAME_CLAIM);
            if (claims.getSubject() == null || username == null) {
                throw new InvalidTokenException("Missing subject");
            }
            return new AuthenticatedUser(Long.parseLong(claims.getSubject()), username);
        } catch (ParseException | JOSEException | NumberFormatException e) {
            throw new InvalidTokenException("Malformed token", e);
        }
    }
}
