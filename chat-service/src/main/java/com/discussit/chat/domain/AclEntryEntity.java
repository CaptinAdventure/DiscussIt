package com.discussit.chat.domain;

import com.discussit.common.acl.AclEntry;
import com.discussit.common.acl.PermissionSet;
import com.discussit.common.acl.SubjectType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "acl_entries")
public class AclEntryEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "guild_id", nullable = false)
    private long guildId;

    @Column(name = "channel_id")
    private Long channelId;

    @Enumerated(EnumType.STRING)
    @Column(name = "subject_type", nullable = false)
    private SubjectType subjectType;

    @Column(name = "subject_id", nullable = false)
    private long subjectId;

    @Column(name = "allow_bits", nullable = false)
    private long allowBits;

    @Column(name = "deny_bits", nullable = false)
    private long denyBits;

    protected AclEntryEntity() {
    }

    public AclEntryEntity(long guildId, Long channelId, SubjectType subjectType, long subjectId) {
        this.guildId = guildId;
        this.channelId = channelId;
        this.subjectType = subjectType;
        this.subjectId = subjectType == SubjectType.EVERYONE ? 0L : subjectId;
    }

    public void set(PermissionSet allow, PermissionSet deny) {
        this.allowBits = allow.bits();
        this.denyBits = deny.bits();
    }

    public AclEntry toEntry() {
        return new AclEntry(channelId, subjectType, subjectId, new PermissionSet(allowBits), new PermissionSet(denyBits));
    }
}
