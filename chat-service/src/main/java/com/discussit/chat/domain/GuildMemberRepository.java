package com.discussit.chat.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface GuildMemberRepository extends JpaRepository<GuildMember, Long> {

    List<GuildMember> findByGuildId(long guildId);

    Optional<GuildMember> findByGuildIdAndUserId(long guildId, long userId);

    boolean existsByGuildIdAndUserId(long guildId, long userId);
}
