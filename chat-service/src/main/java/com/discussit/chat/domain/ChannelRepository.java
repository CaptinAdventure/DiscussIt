package com.discussit.chat.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ChannelRepository extends JpaRepository<Channel, Long> {

    List<Channel> findByGuildIdOrderByPositionAsc(long guildId);

    long countByGuildId(long guildId);
}
