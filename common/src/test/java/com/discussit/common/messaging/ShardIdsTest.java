package com.discussit.common.messaging;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ShardIdsTest {

    @Test
    void explicitConfigurationWins() {
        assertThat(ShardIds.resolve("7", "chat-service-3")).isEqualTo(7);
    }

    @Test
    void statefulSetOrdinalIsUsed() {
        assertThat(ShardIds.resolve(null, "chat-service-3")).isEqualTo(3);
        assertThat(ShardIds.resolve("", "chat-service-12")).isEqualTo(12);
    }

    @Test
    void defaultsToZero() {
        assertThat(ShardIds.resolve(null, "localhost")).isZero();
        assertThat(ShardIds.resolve(null, null)).isZero();
    }
}
