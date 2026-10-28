package com.discussit.common.acl;

/**
 * Individual permissions that can be granted or denied by ACL entries.
 * The bit position is persisted, so never reorder or reuse bits.
 */
public enum Permission {
    VIEW_CHANNEL(0),
    SEND_MESSAGES(1),
    READ_HISTORY(2),
    CREATE_INVITE(3),
    MANAGE_CHANNELS(4),
    MANAGE_GUILD(5),
    MANAGE_PAGE(6),
    MANAGE_ACL(7),
    KICK_MEMBERS(8),
    CONNECT_VOICE(9),
    SPEAK(10),
    VIDEO(11),
    /** Grants every permission at guild level and cannot be overridden by channel entries. */
    ADMINISTRATOR(30);

    private final int bit;

    Permission(int bit) {
        this.bit = bit;
    }

    public long mask() {
        return 1L << bit;
    }
}
