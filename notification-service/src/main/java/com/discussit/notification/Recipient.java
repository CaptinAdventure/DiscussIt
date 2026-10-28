package com.discussit.notification;

public record Recipient(long userId, String username, String email, boolean emailNotifications) {
}
