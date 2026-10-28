package com.discussit.chat;

/**
 * The shard this pod owns. Every guild is pinned to one shard; only that shard processes its commands.
 */
public record ShardIdentity(int id) {
}
