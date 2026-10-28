package com.discussit.common.acl;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Immutable set of {@link Permission}s backed by a bit mask.
 */
public record PermissionSet(long bits) {

    public static final PermissionSet NONE = new PermissionSet(0L);
    public static final PermissionSet ALL = of(Permission.values());

    /** What {@code @everyone} gets in a newly created guild. */
    public static final PermissionSet DEFAULT_EVERYONE = of(
            Permission.VIEW_CHANNEL,
            Permission.SEND_MESSAGES,
            Permission.READ_HISTORY,
            Permission.CREATE_INVITE,
            Permission.CONNECT_VOICE,
            Permission.SPEAK,
            Permission.VIDEO);

    public PermissionSet {
        bits &= allMask();
    }

    public static PermissionSet of(Permission... permissions) {
        long bits = 0;
        for (Permission p : permissions) {
            bits |= p.mask();
        }
        return new PermissionSet(bits);
    }

    /**
     * Parses permission names, rejecting unknown values.
     */
    public static PermissionSet fromNames(Collection<String> names) {
        long bits = 0;
        if (names != null) {
            for (String name : names) {
                bits |= Permission.valueOf(name).mask();
            }
        }
        return new PermissionSet(bits);
    }

    public boolean contains(Permission permission) {
        return (bits & permission.mask()) != 0;
    }

    public PermissionSet plus(PermissionSet other) {
        return new PermissionSet(bits | other.bits);
    }

    public PermissionSet minus(PermissionSet other) {
        return new PermissionSet(bits & ~other.bits);
    }

    public boolean isEmpty() {
        return bits == 0;
    }

    public List<String> names() {
        List<String> names = new ArrayList<>();
        for (Permission p : Permission.values()) {
            if (contains(p)) {
                names.add(p.name());
            }
        }
        return names;
    }

    private static long allMask() {
        long mask = 0;
        for (Permission p : Permission.values()) {
            mask |= p.mask();
        }
        return mask;
    }
}
