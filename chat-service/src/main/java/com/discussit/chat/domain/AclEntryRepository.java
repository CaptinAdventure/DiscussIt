package com.discussit.chat.domain;

import com.discussit.common.acl.SubjectType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface AclEntryRepository extends JpaRepository<AclEntryEntity, Long> {

    List<AclEntryEntity> findByGuildId(long guildId);

    @Query("select e from AclEntryEntity e where e.guildId = :guildId and "
            + "((:channelId is null and e.channelId is null) or e.channelId = :channelId) "
            + "and e.subjectType = :subjectType and e.subjectId = :subjectId")
    Optional<AclEntryEntity> findEntry(long guildId, Long channelId, SubjectType subjectType, long subjectId);

    void deleteByGuildIdAndSubjectTypeAndSubjectId(long guildId, SubjectType subjectType, long subjectId);
}
