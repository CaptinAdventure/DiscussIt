package com.discussit.common.security;

/**
 * Identity extracted from a validated JWT.
 */
public record AuthenticatedUser(long userId, String username) {
}
