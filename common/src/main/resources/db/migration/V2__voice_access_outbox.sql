CREATE TABLE voice_access_outbox (
    event_id UUID PRIMARY KEY,
    guild_id BIGINT NOT NULL,
    channel_id BIGINT,
    user_id BIGINT,
    reason VARCHAR(32) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP WITH TIME ZONE NOT NULL,
    published_at TIMESTAMP WITH TIME ZONE
);
CREATE INDEX idx_voice_access_outbox_pending
    ON voice_access_outbox(next_attempt_at);
