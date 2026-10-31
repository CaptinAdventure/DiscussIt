CREATE TABLE discussit_media.media_room_mapping (
    channel_id BIGINT PRIMARY KEY,
    streaming_room_id VARCHAR(128) NOT NULL UNIQUE,
    room_epoch VARCHAR(128),
    applied_version NUMERIC(20, 0) NOT NULL DEFAULT 0,
    lifecycle_state VARCHAR(32) NOT NULL,
    ensure_operation_id UUID NOT NULL,
    delete_operation_id UUID,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE discussit_media.media_session_mapping (
    local_session_id UUID PRIMARY KEY,
    channel_id BIGINT NOT NULL REFERENCES discussit_media.media_room_mapping(channel_id),
    user_id BIGINT NOT NULL,
    gateway_connection_id VARCHAR(128) NOT NULL,
    streaming_participant_id VARCHAR(128) NOT NULL,
    streaming_session_id VARCHAR(128),
    room_epoch VARCHAR(128),
    desired_state VARCHAR(32) NOT NULL,
    observed_state VARCHAR(32) NOT NULL,
    publish_audio BOOLEAN NOT NULL DEFAULT FALSE,
    publish_video BOOLEAN NOT NULL DEFAULT FALSE,
    desired_publish_audio BOOLEAN NOT NULL DEFAULT FALSE,
    desired_publish_video BOOLEAN NOT NULL DEFAULT FALSE,
    capability_version NUMERIC(20, 0) NOT NULL DEFAULT 0,
    credential_generation NUMERIC(20, 0) NOT NULL DEFAULT 0,
    participant_version NUMERIC(20, 0) NOT NULL DEFAULT 0,
    lease_generation NUMERIC(20, 0) NOT NULL DEFAULT 0,
    lease_expires_at TIMESTAMPTZ,
    operation_generation BIGINT NOT NULL DEFAULT 1,
    resume_handle_hash CHAR(64) NOT NULL,
    provision_operation_id UUID NOT NULL,
    credential_operation_id UUID,
    capability_operation_id UUID,
    termination_operation_id UUID,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    UNIQUE (room_epoch, streaming_participant_id)
);

CREATE UNIQUE INDEX uq_media_active_connection
    ON discussit_media.media_session_mapping(channel_id, user_id, gateway_connection_id)
    WHERE desired_state <> 'ENDED';
CREATE INDEX idx_media_sessions_channel ON discussit_media.media_session_mapping(channel_id, desired_state);
CREATE INDEX idx_media_sessions_user ON discussit_media.media_session_mapping(user_id, desired_state);

CREATE TABLE discussit_media.media_source_projection (
    local_session_id UUID NOT NULL REFERENCES discussit_media.media_session_mapping(local_session_id) ON DELETE CASCADE,
    source_id VARCHAR(128) NOT NULL,
    source_kind VARCHAR(32) NOT NULL,
    stream_id VARCHAR(128) NOT NULL,
    media_kind VARCHAR(32) NOT NULL,
    ssrc BIGINT NOT NULL,
    state VARCHAR(32) NOT NULL,
    PRIMARY KEY (local_session_id, source_id)
);

CREATE TABLE discussit_media.media_callback_receipt (
    event_id UUID PRIMARY KEY,
    received_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE discussit_media.media_callback_pending (
    event_id UUID PRIMARY KEY REFERENCES discussit_media.media_callback_receipt(event_id) ON DELETE CASCADE,
    streaming_room_id VARCHAR(128) NOT NULL,
    room_epoch VARCHAR(128) NOT NULL,
    room_version NUMERIC(20, 0) NOT NULL,
    envelope JSONB,
    reconcile_required BOOLEAN NOT NULL DEFAULT FALSE,
    required_snapshot_version NUMERIC(20, 0),
    received_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_media_callback_pending_room
    ON discussit_media.media_callback_pending(streaming_room_id, room_epoch, room_version);

CREATE TABLE discussit_media.media_operation_outbox (
    operation_id UUID PRIMARY KEY,
    operation_type VARCHAR(32) NOT NULL,
    channel_id BIGINT NOT NULL,
    local_session_id UUID,
    room_epoch VARCHAR(128),
    payload JSONB NOT NULL DEFAULT '{}'::jsonb,
    publish_audio BOOLEAN,
    publish_video BOOLEAN,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_media_operation_pending
    ON discussit_media.media_operation_outbox(next_attempt_at)
    WHERE completed_at IS NULL;

CREATE TABLE discussit_media.media_capability_lease (
    local_session_id UUID PRIMARY KEY REFERENCES discussit_media.media_session_mapping(local_session_id),
    next_operation_id UUID NOT NULL,
    next_renewal_at TIMESTAMPTZ NOT NULL,
    last_success_at TIMESTAMPTZ
);
