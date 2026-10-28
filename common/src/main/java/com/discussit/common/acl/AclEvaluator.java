package com.discussit.common.acl;

import java.util.Collection;

/**
 * Computes effective permissions from ACL entries.
 *
 * <p>Evaluation order (later steps override earlier ones; within a step deny wins over allow):
 * <ol>
 *     <li>non-members have no permissions, the guild owner has every permission</li>
 *     <li>guild-wide {@code EVERYONE} entry</li>
 *     <li>guild-wide entry for the user</li>
 *     <li>{@link Permission#ADMINISTRATOR} at guild level short-circuits to every permission</li>
 *     <li>channel {@code EVERYONE} entry</li>
 *     <li>channel entry for the user</li>
 *     <li>without {@link Permission#VIEW_CHANNEL} on a channel the user has no permissions on it</li>
 * </ol>
 * There are no roles: every grant is an explicit entry on a guild or channel.
 */
public final class AclEvaluator {

    private AclEvaluator() {
    }

    public static PermissionSet effective(long userId, long ownerId, boolean member,
                                          Collection<AclEntry> entries, Long channelId) {
        if (!member) {
            return PermissionSet.NONE;
        }
        if (userId == ownerId) {
            return PermissionSet.ALL;
        }
        PermissionSet perms = PermissionSet.NONE;
        perms = apply(perms, entries, null, SubjectType.EVERYONE, userId);
        perms = apply(perms, entries, null, SubjectType.USER, userId);
        if (perms.contains(Permission.ADMINISTRATOR)) {
            return PermissionSet.ALL;
        }
        if (channelId == null) {
            return perms;
        }
        perms = apply(perms, entries, channelId, SubjectType.EVERYONE, userId);
        perms = apply(perms, entries, channelId, SubjectType.USER, userId);
        return perms.contains(Permission.VIEW_CHANNEL) ? perms : PermissionSet.NONE;
    }

    public static boolean has(long userId, long ownerId, boolean member, Collection<AclEntry> entries,
                              Long channelId, Permission permission) {
        return effective(userId, ownerId, member, entries, channelId).contains(permission);
    }

    private static PermissionSet apply(PermissionSet perms, Collection<AclEntry> entries, Long channelId,
                                       SubjectType type, long userId) {
        PermissionSet allow = PermissionSet.NONE;
        PermissionSet deny = PermissionSet.NONE;
        for (AclEntry entry : entries) {
            if (entry.matches(channelId, type, userId)) {
                allow = allow.plus(entry.allow());
                deny = deny.plus(entry.deny());
            }
        }
        return perms.plus(allow).minus(deny);
    }
}
