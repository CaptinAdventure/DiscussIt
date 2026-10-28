package com.discussit.chat.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface GuildRepository extends JpaRepository<Guild, Long> {

    List<Guild> findByShardId(int shardId);
}
