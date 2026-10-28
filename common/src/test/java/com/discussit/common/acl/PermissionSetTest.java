package com.discussit.common.acl;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PermissionSetTest {

    @Test
    void namesRoundTrip() {
        PermissionSet set = PermissionSet.fromNames(List.of("SEND_MESSAGES", "MANAGE_PAGE"));

        assertThat(set.names()).containsExactly("SEND_MESSAGES", "MANAGE_PAGE");
        assertThat(PermissionSet.fromNames(set.names())).isEqualTo(set);
    }

    @Test
    void rejectsUnknownNames() {
        assertThatThrownBy(() -> PermissionSet.fromNames(List.of("FLY"))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unknownBitsAreDropped() {
        assertThat(new PermissionSet(-1L)).isEqualTo(PermissionSet.ALL);
    }
}
