package com.discussit.common.acl;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.discussit.common.acl.Permission.ADMINISTRATOR;
import static com.discussit.common.acl.Permission.MANAGE_ACL;
import static com.discussit.common.acl.Permission.SEND_MESSAGES;
import static com.discussit.common.acl.Permission.VIEW_CHANNEL;
import static org.assertj.core.api.Assertions.assertThat;

class AclEvaluatorTest {

    private static final long OWNER = 1;
    private static final long USER = 2;
    private static final long CHANNEL = 10;

    private final AclEntry everyoneDefault = AclEntry.everyone(null, PermissionSet.DEFAULT_EVERYONE, PermissionSet.NONE);

    @Test
    void nonMembersHaveNothing() {
        assertThat(AclEvaluator.effective(USER, OWNER, false, List.of(everyoneDefault), null)).isEqualTo(PermissionSet.NONE);
    }

    @Test
    void ownerHasEverything() {
        assertThat(AclEvaluator.effective(OWNER, OWNER, true, List.of(), CHANNEL)).isEqualTo(PermissionSet.ALL);
    }

    @Test
    void everyoneEntryAppliesToMembers() {
        PermissionSet perms = AclEvaluator.effective(USER, OWNER, true, List.of(everyoneDefault), CHANNEL);

        assertThat(perms.contains(SEND_MESSAGES)).isTrue();
        assertThat(perms.contains(MANAGE_ACL)).isFalse();
    }

    @Test
    void userEntryOverridesEveryone() {
        var entries = List.of(everyoneDefault,
                AclEntry.user(null, USER, PermissionSet.of(MANAGE_ACL), PermissionSet.of(SEND_MESSAGES)));

        PermissionSet perms = AclEvaluator.effective(USER, OWNER, true, entries, null);

        assertThat(perms.contains(MANAGE_ACL)).isTrue();
        assertThat(perms.contains(SEND_MESSAGES)).isFalse();
    }

    @Test
    void channelEntriesOverrideGuildEntries() {
        var entries = List.of(everyoneDefault,
                AclEntry.everyone(CHANNEL, PermissionSet.NONE, PermissionSet.of(SEND_MESSAGES)),
                AclEntry.user(CHANNEL, USER, PermissionSet.of(SEND_MESSAGES), PermissionSet.NONE));

        assertThat(AclEvaluator.has(USER, OWNER, true, entries, CHANNEL, SEND_MESSAGES)).isTrue();
        assertThat(AclEvaluator.has(3, OWNER, true, entries, CHANNEL, SEND_MESSAGES)).isFalse();
        // other channels are unaffected
        assertThat(AclEvaluator.has(3, OWNER, true, entries, 11L, SEND_MESSAGES)).isTrue();
    }

    @Test
    void denyWinsWithinTheSameEntry() {
        var entries = List.of(AclEntry.everyone(null, PermissionSet.of(VIEW_CHANNEL, SEND_MESSAGES), PermissionSet.of(SEND_MESSAGES)));

        assertThat(AclEvaluator.has(USER, OWNER, true, entries, null, SEND_MESSAGES)).isFalse();
    }

    @Test
    void privateChannelHidesEverything() {
        var entries = List.of(everyoneDefault, AclEntry.everyone(CHANNEL, PermissionSet.NONE, PermissionSet.of(VIEW_CHANNEL)));

        assertThat(AclEvaluator.effective(USER, OWNER, true, entries, CHANNEL)).isEqualTo(PermissionSet.NONE);
    }

    @Test
    void administratorIgnoresChannelDenies() {
        var entries = List.of(everyoneDefault,
                AclEntry.user(null, USER, PermissionSet.of(ADMINISTRATOR), PermissionSet.NONE),
                AclEntry.everyone(CHANNEL, PermissionSet.NONE, PermissionSet.of(VIEW_CHANNEL)));

        assertThat(AclEvaluator.effective(USER, OWNER, true, entries, CHANNEL)).isEqualTo(PermissionSet.ALL);
    }
}
