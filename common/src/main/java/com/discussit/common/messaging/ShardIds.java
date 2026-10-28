package com.discussit.common.messaging;

/**
 * Derives a chat-service shard id. In Kubernetes chat-service runs as a StatefulSet so the pod ordinal
 * ({@code chat-service-3}) is a stable shard id.
 */
public final class ShardIds {

    private ShardIds() {
    }

    public static int resolve(String configured, String hostname) {
        if (configured != null && !configured.isBlank()) {
            return Integer.parseInt(configured.trim());
        }
        if (hostname != null) {
            int dash = hostname.lastIndexOf('-');
            if (dash >= 0 && dash < hostname.length() - 1) {
                try {
                    return Integer.parseInt(hostname.substring(dash + 1));
                } catch (NumberFormatException ignored) {
                    // fall through
                }
            }
        }
        return 0;
    }
}
