package com.discussit.chat.service;

import com.discussit.chat.domain.Guild;
import com.discussit.chat.domain.GuildMember;
import com.discussit.common.acl.AclEntry;
import com.discussit.common.acl.AclEvaluator;
import com.discussit.common.acl.Permission;
import com.discussit.common.acl.PermissionSet;

import java.util.List;

/**
 * Snapshot of a guild's membership and ACL used to evaluate permissions while handling a command.
 */
record GuildContext(Guild guild, List<GuildMember> members, List<AclEntry> acl) {

    boolean isMember(long userId) {
        return members.stream().anyMatch(m -> m.getUserId() == userId);
    }

    PermissionSet permissions(long userId, Long channelId) {
        return AclEvaluator.effective(userId, guild.getOwnerId(), isMember(userId), acl, channelId);
    }

    void require(long userId, Long channelId, Permission permission) {
        if (!permissions(userId, channelId).contains(permission)) {
            throw CommandException.forbidden();
        }
    }

    List<Long> viewers(long channelId) {
        return members.stream()
                .map(GuildMember::getUserId)
                .filter(id -> permissions(id, channelId).contains(Permission.VIEW_CHANNEL))
                .toList();
    }
}
