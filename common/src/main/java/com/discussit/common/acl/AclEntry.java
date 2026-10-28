package com.discussit.common.acl;

/**
 * A single access control entry.
 *
 * @param channelId   {@code null} for a guild-wide entry, otherwise the channel the entry is scoped to
 * @param subjectType who the entry applies to
 * @param subjectId   user id for {@link SubjectType#USER}, 0 for {@link SubjectType#EVERYONE}
 * @param allow       permissions explicitly granted
 * @param deny        permissions explicitly denied (deny wins over allow within the same entry)
 */
public record AclEntry(Long channelId, SubjectType subjectType, long subjectId, PermissionSet allow, PermissionSet deny) {

    public static AclEntry everyone(Long channelId, PermissionSet allow, PermissionSet deny) {
        return new AclEntry(channelId, SubjectType.EVERYONE, 0L, allow, deny);
    }

    public static AclEntry user(Long channelId, long userId, PermissionSet allow, PermissionSet deny) {
        return new AclEntry(channelId, SubjectType.USER, userId, allow, deny);
    }

    boolean matches(Long channel, SubjectType type, long subject) {
        boolean sameChannel = channelId == null ? channel == null : channelId.equals(channel);
        return sameChannel && subjectType == type && (type == SubjectType.EVERYONE || subjectId == subject);
    }
}
