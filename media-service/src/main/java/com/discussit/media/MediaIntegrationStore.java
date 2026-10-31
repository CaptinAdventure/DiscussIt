package com.discussit.media;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigInteger;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@DependsOn("mediaFlyway")
public class MediaIntegrationStore {

    public record Room(long channelId, String roomId, String roomEpoch, BigInteger appliedVersion,
                       String state, UUID ensureOperationId, UUID deleteOperationId) {
    }

    public record Session(UUID localId, long channelId, long userId, String connectionId, String participantId,
                          String mediaSessionId, String roomEpoch, String desiredState, String observedState,
                          boolean publishAudio, boolean publishVideo, boolean desiredPublishAudio,
                          boolean desiredPublishVideo, BigInteger capabilityVersion, BigInteger credentialGeneration,
                          BigInteger participantVersion, BigInteger leaseGeneration, Instant leaseExpiresAt, long operationGeneration,
                          String resumeHandleHash, UUID provisionOperationId, UUID credentialOperationId,
                          UUID capabilityOperationId, UUID terminationOperationId) {
    }

    public record PendingCallback(UUID eventId, String roomId, String roomEpoch, BigInteger roomVersion,
                                  String envelope, boolean reconcileRequired, BigInteger requiredVersion) {
    }

    public record CredentialOperation(Session session, UUID operationId, Instant nextAttemptAt) {
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public MediaIntegrationStore(@Qualifier("mediaWriterJdbc") JdbcTemplate jdbc,
                                 @Qualifier("mediaWriterTransactionManager") PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
    }

    public Room ensureRoomMapping(long channelId, Instant now) {
        return transactions.execute(status -> {
            jdbc.update("""
                    INSERT INTO discussit_media.media_room_mapping
                        (channel_id, streaming_room_id, lifecycle_state, ensure_operation_id, created_at, updated_at)
                    VALUES (?, ?, 'CREATING', ?, ?, ?)
                    ON CONFLICT (channel_id) DO NOTHING
                    """, channelId, UUID.randomUUID().toString(), UUID.randomUUID(), Timestamp.from(now),
                    Timestamp.from(now));
            return roomByChannel(channelId).orElseThrow();
        });
    }

    public Optional<Room> roomByChannel(long channelId) {
        return jdbc.query("""
                        SELECT channel_id, streaming_room_id, room_epoch, applied_version, lifecycle_state,
                               ensure_operation_id, delete_operation_id
                        FROM discussit_media.media_room_mapping WHERE channel_id = ?
                        """, this::room, channelId).stream().findFirst();
    }

    public Optional<Room> roomByExternalId(String roomId) {
        return jdbc.query("""
                        SELECT channel_id, streaming_room_id, room_epoch, applied_version, lifecycle_state,
                               ensure_operation_id, delete_operation_id
                        FROM discussit_media.media_room_mapping WHERE streaming_room_id = ?
                        """, this::room, roomId).stream().findFirst();
    }

    public void roomEnsured(long channelId, String epoch, BigInteger version, Instant now) {
        jdbc.update("""
                UPDATE discussit_media.media_room_mapping
                SET room_epoch = ?, applied_version = ?, lifecycle_state = 'ACTIVE', updated_at = ?
                WHERE channel_id = ?
                """, epoch, version, Timestamp.from(now), channelId);
    }

    public Session createOrLoadSession(long channelId, long userId, String connectionId, String participantId,
                                       String resumeHash, boolean audio, boolean video, Instant now) {
        return transactions.execute(status -> {
            Optional<Session> existing = activeForConnection(channelId, userId, connectionId);
            if (existing.isPresent()) return existing.get();
            UUID localId = UUID.randomUUID();
            UUID operationId = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO discussit_media.media_session_mapping
                        (local_session_id, channel_id, user_id, gateway_connection_id, streaming_participant_id,
                         room_epoch, desired_state, observed_state, publish_audio, publish_video,
                         desired_publish_audio, desired_publish_video,
                         resume_handle_hash, provision_operation_id, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, (SELECT room_epoch FROM discussit_media.media_room_mapping WHERE channel_id = ?),
                            'PROVISIONING', 'PROVISIONING', ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (channel_id, user_id, gateway_connection_id)
                        WHERE desired_state <> 'ENDED' DO NOTHING
                    """, localId, channelId, userId, connectionId, participantId, channelId, audio, video,
                    audio, video, resumeHash, operationId, Timestamp.from(now), Timestamp.from(now));
            Session created = activeForConnection(channelId, userId, connectionId).orElseThrow();
            if (created.localId().equals(localId)) {
                jdbc.update("""
                        INSERT INTO discussit_media.media_operation_outbox
                            (operation_id, operation_type, channel_id, local_session_id, room_epoch,
                             publish_audio, publish_video, next_attempt_at, created_at)
                        VALUES (?, 'PROVISION', ?, ?, ?, ?, ?, ?, ?)
                        """, operationId, channelId, localId, created.roomEpoch(), audio, video,
                        Timestamp.from(now.plusSeconds(30)), Timestamp.from(now));
            }
            return created;
        });
    }

    public Optional<Session> activeForConnection(long channelId, long userId, String connectionId) {
        return jdbc.query("""
                        SELECT * FROM discussit_media.media_session_mapping
                        WHERE channel_id = ? AND user_id = ? AND gateway_connection_id = ?
                          AND desired_state <> 'ENDED'
                        """, this::session, channelId, userId, connectionId).stream().findFirst();
    }

    public Optional<Session> sessionById(UUID localId) {
        return jdbc.query("SELECT * FROM discussit_media.media_session_mapping WHERE local_session_id = ?",
                this::session, localId).stream().findFirst();
    }

    public List<Session> sessionsInChannel(long channelId) {
        return jdbc.query("""
                SELECT * FROM discussit_media.media_session_mapping
                WHERE channel_id = ? AND desired_state <> 'ENDED' ORDER BY created_at
                """, this::session, channelId);
    }

    public List<Session> sessionsInEpoch(long channelId, String epoch) {
        return jdbc.query("""
                SELECT * FROM discussit_media.media_session_mapping
                WHERE channel_id = ? AND room_epoch = ? ORDER BY created_at
                """, this::session, channelId, epoch);
    }

    public List<MediaSource> mediaSources(UUID localSessionId) {
        return jdbc.query("""
                SELECT source_id, source_kind, stream_id, media_kind, ssrc, state
                FROM discussit_media.media_source_projection WHERE local_session_id = ?
                """, (rs, row) -> new MediaSource(rs.getString("source_id"), rs.getString("source_kind"),
                rs.getString("stream_id"), rs.getString("media_kind"), rs.getLong("ssrc"),
                rs.getString("state")), localSessionId);
    }

    public Optional<Session> sessionByParticipant(long channelId, String participantId, String epoch) {
        return jdbc.query("""
                SELECT * FROM discussit_media.media_session_mapping
                WHERE channel_id = ? AND streaming_participant_id = ? AND room_epoch = ?
                """, this::session, channelId, participantId, epoch).stream().findFirst();
    }

    public Optional<Session> sessionByResumeHash(long channelId, long userId, String hash) {
        return jdbc.query("""
                        SELECT * FROM discussit_media.media_session_mapping
                        WHERE channel_id = ? AND user_id = ? AND resume_handle_hash = ?
                          AND desired_state <> 'ENDED'
                        """, this::session, channelId, userId, hash).stream().findFirst();
    }

    public List<Session> sessionsForOwner(long channelId, long userId) {
        return jdbc.query("""
                SELECT * FROM discussit_media.media_session_mapping
                WHERE channel_id = ? AND user_id = ? AND desired_state <> 'ENDED'
                """, this::session, channelId, userId);
    }

    public boolean rotateResumeHandle(UUID localId, long userId, String oldHash, String newHash,
                                      String connectionId, Instant now) {
        return jdbc.update("""
                UPDATE discussit_media.media_session_mapping
                SET resume_handle_hash = ?, gateway_connection_id = ?, operation_generation = operation_generation + 1,
                    updated_at = ?
                WHERE local_session_id = ? AND user_id = ? AND resume_handle_hash = ?
                  AND desired_state <> 'ENDED'
                """, newHash, connectionId, Timestamp.from(now), localId, userId, oldHash) == 1;
    }

    public void restoreResumeHandle(UUID localId, long userId, String expectedHash, String priorHash,
                                    String expectedConnectionId, String priorConnectionId,
                                    long expectedGeneration, Instant now) {
        jdbc.update("""
                UPDATE discussit_media.media_session_mapping
                SET resume_handle_hash = ?, gateway_connection_id = ?, operation_generation = operation_generation - 1,
                    updated_at = ?
                WHERE local_session_id = ? AND user_id = ? AND resume_handle_hash = ?
                  AND gateway_connection_id = ? AND operation_generation = ? AND desired_state <> 'ENDED'
                """, priorHash, priorConnectionId, Timestamp.from(now), localId, userId, expectedHash,
                expectedConnectionId, expectedGeneration);
    }

    public boolean sessionProvisioned(UUID localId, String epoch, String sessionId, String state,
                                  String capVersion, String credentialGeneration, String leaseGeneration,
                                  Instant leaseExpiresAt, Instant now) {
        int changed = jdbc.update("""
                UPDATE discussit_media.media_session_mapping
                SET room_epoch = ?, streaming_session_id = ?,
                    observed_state = CASE WHEN observed_state = 'PROVISIONING' THEN ? ELSE observed_state END,
                    desired_state = 'PROVISIONED',
                    capability_version = ?, credential_generation = COALESCE(?, credential_generation),
                    lease_generation = ?, lease_expires_at = ?,
                    desired_publish_audio = publish_audio, desired_publish_video = publish_video, updated_at = ?
                WHERE local_session_id = ? AND desired_state = 'PROVISIONING'
                """, epoch, sessionId, state, new BigInteger(capVersion),
                credentialGeneration == null ? null : new BigInteger(credentialGeneration), new BigInteger(leaseGeneration),
                Timestamp.from(leaseExpiresAt), Timestamp.from(now), localId);
        if (changed > 0) {
            jdbc.update("""
                    UPDATE discussit_media.media_operation_outbox SET completed_at = ?
                    WHERE operation_id = ?
                    """, Timestamp.from(now), sessionById(localId).orElseThrow().provisionOperationId());
            jdbc.update("""
                    INSERT INTO discussit_media.media_capability_lease
                        (local_session_id, next_operation_id, next_renewal_at, last_success_at)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT (local_session_id) DO UPDATE SET
                        next_operation_id = EXCLUDED.next_operation_id,
                        next_renewal_at = EXCLUDED.next_renewal_at,
                        last_success_at = EXCLUDED.last_success_at
                    """, localId, UUID.randomUUID(), Timestamp.from(now.plusSeconds(20)), Timestamp.from(now));
        }
        return changed > 0;
    }

    public void retainProvisionedSessionForTermination(UUID localId, String epoch, String sessionId, Instant now) {
        jdbc.update("""
                UPDATE discussit_media.media_session_mapping
                SET room_epoch = ?, streaming_session_id = ?, updated_at = ?
                WHERE local_session_id = ? AND desired_state IN ('END_REQUESTED', 'ENDED')
                """, epoch, sessionId, Timestamp.from(now), localId);
    }

    public boolean credentialOperation(UUID localId, UUID operationId, Instant now) {
        return transactions.execute(status -> {
            Session session = sessionById(localId).orElse(null);
            if (session == null || "ENDED".equals(session.desiredState())
                    || "END_REQUESTED".equals(session.desiredState())) return false;
            jdbc.update("""
                    UPDATE discussit_media.media_operation_outbox SET completed_at = ?
                    WHERE local_session_id = ? AND operation_type = 'CREDENTIAL' AND completed_at IS NULL
                    """, Timestamp.from(now), localId);
            int changed = jdbc.update("""
                    UPDATE discussit_media.media_session_mapping SET credential_operation_id = ?, updated_at = ?
                    WHERE local_session_id = ? AND operation_generation = ? AND desired_state = ?
                    """, operationId, Timestamp.from(now), localId, session.operationGeneration(),
                    session.desiredState());
            if (changed != 1) return false;
            jdbc.update("""
                    INSERT INTO discussit_media.media_operation_outbox
                        (operation_id, operation_type, channel_id, local_session_id, room_epoch,
                         payload, next_attempt_at, created_at)
                    VALUES (?, 'CREDENTIAL', ?, ?, ?, '{}'::jsonb, ?, ?)
                    """, operationId, session.channelId(), localId, session.roomEpoch(),
                    Timestamp.from(now.plusSeconds(1)), Timestamp.from(now));
            return true;
        });
    }

    public Optional<CredentialOperation> currentCredentialOperation(UUID localId) {
        return jdbc.query("""
                SELECT s.*, o.operation_id AS current_credential_operation_id,
                       o.next_attempt_at AS credential_next_attempt_at
                FROM discussit_media.media_session_mapping s
                JOIN discussit_media.media_operation_outbox o ON o.operation_id = s.credential_operation_id
                WHERE s.local_session_id = ? AND o.operation_type = 'CREDENTIAL' AND o.completed_at IS NULL
                """, (rs, row) -> new CredentialOperation(session(rs, row),
                rs.getObject("current_credential_operation_id", UUID.class),
                rs.getTimestamp("credential_next_attempt_at").toInstant()), localId).stream().findFirst();
    }

    public List<CredentialOperation> credentialOperationsDue(Instant now) {
        return jdbc.query("""
                SELECT s.*, o.operation_id AS current_credential_operation_id,
                       o.next_attempt_at AS credential_next_attempt_at
                FROM discussit_media.media_session_mapping s
                JOIN discussit_media.media_operation_outbox o ON o.operation_id = s.credential_operation_id
                WHERE o.operation_type = 'CREDENTIAL' AND o.completed_at IS NULL
                  AND o.next_attempt_at <= ? AND s.desired_state IN ('PROVISIONED', 'PROVISIONING')
                ORDER BY o.created_at
                """, (rs, row) -> new CredentialOperation(session(rs, row),
                rs.getObject("current_credential_operation_id", UUID.class),
                rs.getTimestamp("credential_next_attempt_at").toInstant()), Timestamp.from(now));
    }

    public boolean credentialIssued(UUID localId, UUID operationId, String generation, Instant now) {
        BigInteger issuedGeneration = new BigInteger(generation);
        return transactions.execute(status -> {
            Session session = sessionById(localId).orElse(null);
            if (session == null || !operationId.equals(session.credentialOperationId())
                    || "ENDED".equals(session.desiredState()) || "END_REQUESTED".equals(session.desiredState())
                    || issuedGeneration.compareTo(session.credentialGeneration()) < 0) return false;
            if (issuedGeneration.compareTo(session.credentialGeneration()) > 0) {
                int changed = jdbc.update("""
                        UPDATE discussit_media.media_session_mapping
                        SET credential_generation = ?, updated_at = ?
                        WHERE local_session_id = ? AND credential_operation_id = ?
                          AND operation_generation = ? AND desired_state = ?
                        """, issuedGeneration, Timestamp.from(now), localId, operationId,
                        session.operationGeneration(), session.desiredState());
                if (changed != 1) return false;
            }
            jdbc.update("""
                    UPDATE discussit_media.media_operation_outbox SET completed_at = ?
                    WHERE operation_id = ?
                    """, Timestamp.from(now), operationId);
            return true;
        });
    }

    public void credentialOperationCancelled(UUID operationId, Instant now) {
        jdbc.update("""
                UPDATE discussit_media.media_operation_outbox SET completed_at = ?
                WHERE operation_id = ? AND operation_type = 'CREDENTIAL' AND completed_at IS NULL
                """, Timestamp.from(now), operationId);
    }

    public UUID requestTermination(UUID localId, Instant now) {
        return transactions.execute(status -> {
            UUID operationId = UUID.randomUUID();
            int changed = jdbc.update("""
                    UPDATE discussit_media.media_session_mapping
                    SET desired_state = 'END_REQUESTED', termination_operation_id = ?,
                        capability_operation_id = NULL, operation_generation = operation_generation + 1,
                        updated_at = ?
                    WHERE local_session_id = ? AND (
                        desired_state NOT IN ('END_REQUESTED', 'ENDED')
                        OR (desired_state = 'END_REQUESTED' AND termination_operation_id IS NULL)
                    )
                    """, operationId, Timestamp.from(now), localId);
            if (changed > 0) {
                jdbc.update("""
                        UPDATE discussit_media.media_operation_outbox SET completed_at = ?
                        WHERE local_session_id = ? AND operation_type = 'CAPABILITIES' AND completed_at IS NULL
                        """, Timestamp.from(now), localId);
                Session session = sessionById(localId).orElseThrow();
                jdbc.update("""
                        INSERT INTO discussit_media.media_operation_outbox
                            (operation_id, operation_type, channel_id, local_session_id, room_epoch,
                             payload, next_attempt_at, created_at)
                        VALUES (?, 'TERMINATE', ?, ?, ?, '{}'::jsonb, ?, ?)
                        """, operationId, session.channelId(), localId, session.roomEpoch(),
                        Timestamp.from(now), Timestamp.from(now));
            } else {
                Session session = sessionById(localId).orElseThrow();
                operationId = session.terminationOperationId();
            }
            return operationId;
        });
    }

    public void terminationCompleted(UUID localId, Instant now) {
        transactions.executeWithoutResult(status -> {
            jdbc.update("""
                    UPDATE discussit_media.media_session_mapping
                    SET desired_state = 'ENDED', observed_state = 'ENDED', updated_at = ?
                    WHERE local_session_id = ? AND desired_state <> 'ENDED'
                    """, Timestamp.from(now), localId);
            jdbc.update("""
                    UPDATE discussit_media.media_operation_outbox SET completed_at = ?
                    WHERE local_session_id = ? AND operation_type = 'TERMINATE' AND completed_at IS NULL
                    """, Timestamp.from(now), localId);
            jdbc.update("""
                    UPDATE discussit_media.media_operation_outbox SET completed_at = ?
                    WHERE local_session_id = ? AND operation_type = 'PROVISION' AND completed_at IS NULL
                    """, Timestamp.from(now), localId);
        });
    }

    public void operationRetry(UUID operationId, Instant nextAttemptAt) {
        transactions.execute(status -> {
            Integer attempts = jdbc.query("""
                            SELECT attempts FROM discussit_media.media_operation_outbox
                            WHERE operation_id = ? AND completed_at IS NULL
                            """, rs -> rs.next() ? rs.getInt(1) : null, operationId);
            if (attempts == null) return null;
            long baseMillis = Math.min(30_000L, 2_000L << Math.min(attempts, 4));
            long jitter = java.util.concurrent.ThreadLocalRandom.current()
                    .nextLong(Math.max(1L, baseMillis / 2), baseMillis + 1);
            Instant now = Instant.now();
            Instant retryAt = now.plusMillis(jitter);
            if (nextAttemptAt.isAfter(now.plusSeconds(30))) retryAt = nextAttemptAt;
            jdbc.update("""
                    UPDATE discussit_media.media_operation_outbox
                    SET attempts = attempts + 1, next_attempt_at = ?
                    WHERE operation_id = ? AND completed_at IS NULL
                    """, Timestamp.from(retryAt), operationId);
            return null;
        });
    }

    public List<Session> terminationOperationsDue(Instant now) {
        jdbc.update("""
                UPDATE discussit_media.media_operation_outbox o SET completed_at = ?
                WHERE o.operation_type = 'TERMINATE' AND o.completed_at IS NULL
                  AND NOT EXISTS (
                      SELECT 1 FROM discussit_media.media_session_mapping s
                      WHERE s.local_session_id = o.local_session_id
                        AND s.termination_operation_id = o.operation_id
                        AND s.desired_state = 'END_REQUESTED'
                  )
                """, Timestamp.from(now));
        return jdbc.query("""
                SELECT s.* FROM discussit_media.media_session_mapping s
                JOIN discussit_media.media_operation_outbox o ON o.local_session_id = s.local_session_id
                  AND o.operation_id = s.termination_operation_id
                WHERE s.desired_state = 'END_REQUESTED'
                  AND o.operation_type = 'TERMINATE' AND o.completed_at IS NULL AND o.next_attempt_at <= ?
                ORDER BY o.created_at
                """, this::session, Timestamp.from(now));
    }

    public List<Session> provisioningOperationsDue(Instant now) {
        return jdbc.query("""
                SELECT s.* FROM discussit_media.media_session_mapping s
                JOIN discussit_media.media_operation_outbox o ON o.local_session_id = s.local_session_id
                WHERE o.operation_type = 'PROVISION' AND o.completed_at IS NULL
                  AND o.next_attempt_at <= ? AND s.desired_state = 'PROVISIONING'
                ORDER BY o.created_at
                """, this::session, Timestamp.from(now));
    }

    public void provisioningExpired(UUID localId, UUID operationId, Instant now) {
        transactions.executeWithoutResult(status -> {
            jdbc.update("""
                    UPDATE discussit_media.media_session_mapping SET desired_state = 'ENDED',
                        observed_state = 'ENDED', updated_at = ?
                    WHERE local_session_id = ? AND desired_state = 'PROVISIONING'
                    """, Timestamp.from(now), localId);
            jdbc.update("""
                    UPDATE discussit_media.media_operation_outbox SET completed_at = ?
                    WHERE operation_id = ?
                    """, Timestamp.from(now), operationId);
        });
    }

    public void updateLease(UUID localId, String capabilityVersion, String generation,
                            Instant expiresAt, Instant now) {
        jdbc.update("""
                UPDATE discussit_media.media_session_mapping
                SET capability_version = ?, lease_generation = ?, lease_expires_at = ?, updated_at = ?
                WHERE local_session_id = ? AND desired_state <> 'ENDED'
                """, new BigInteger(capabilityVersion), new BigInteger(generation), Timestamp.from(expiresAt),
                Timestamp.from(now), localId);
        jdbc.update("""
                UPDATE discussit_media.media_capability_lease SET next_operation_id = ?,
                    next_renewal_at = ?, last_success_at = ? WHERE local_session_id = ?
                """, UUID.randomUUID(), Timestamp.from(now.plusSeconds(20)), Timestamp.from(now), localId);
    }

    public void applyRosterState(long channelId, String epoch, BigInteger version, String roomState,
                                 List<RosterState> participants, Instant now) {
        transactions.executeWithoutResult(status -> {
            Room room = roomByChannel(channelId).orElseThrow();
            if (version.compareTo(room.appliedVersion()) < 0) return;
            if (room.roomEpoch() != null && !room.roomEpoch().equals(epoch)) {
                jdbc.update("""
                        UPDATE discussit_media.media_session_mapping SET desired_state = 'ENDED',
                            observed_state = 'ENDED', updated_at = ?
                        WHERE channel_id = ? AND room_epoch = ? AND desired_state <> 'ENDED'
                        """, Timestamp.from(now), channelId, room.roomEpoch());
            }
            jdbc.update("""
                    UPDATE discussit_media.media_room_mapping SET room_epoch = ?, applied_version = ?,
                        lifecycle_state = ?, updated_at = ? WHERE channel_id = ?
                    """, epoch, version, roomState, Timestamp.from(now), channelId);
            jdbc.update("""
                    DELETE FROM discussit_media.media_callback_pending
                    WHERE streaming_room_id = ? AND room_epoch <> ?
                    """, room.roomId(), epoch);
            jdbc.update("""
                    DELETE FROM discussit_media.media_callback_pending
                    WHERE streaming_room_id = ? AND room_epoch = ? AND room_version <= ?
                    """, room.roomId(), epoch, version);
            for (RosterState participant : participants) {
                Session local = sessionByParticipant(channelId, participant.participantId(), epoch).orElse(null);
                if (local == null) continue;
                BigInteger leaseGeneration = participant.leaseGeneration() == null
                        ? null : new BigInteger(participant.leaseGeneration());
                jdbc.update("""
                        UPDATE discussit_media.media_session_mapping
                        SET observed_state = ?, capability_version = ?,
                            lease_expires_at = CASE WHEN ? IS NOT NULL AND ? > lease_generation
                                THEN ? ELSE lease_expires_at END,
                            lease_generation = CASE WHEN ? IS NOT NULL AND ? > lease_generation
                                THEN ? ELSE lease_generation END,
                            publish_audio = COALESCE(?, publish_audio),
                            publish_video = COALESCE(?, publish_video), updated_at = ?
                        WHERE channel_id = ? AND streaming_participant_id = ? AND room_epoch = ?
                          AND desired_state <> 'ENDED'
                        """, participant.state(), value(participant.capabilityVersion(), local.capabilityVersion()),
                        leaseGeneration, leaseGeneration,
                        participant.leaseExpiresAt() == null ? null : Timestamp.from(participant.leaseExpiresAt()),
                        leaseGeneration, leaseGeneration, leaseGeneration,
                        participant.publishAudio(), participant.publishVideo(),
                        Timestamp.from(now), channelId, participant.participantId(), epoch);
                replaceMediaSources(local.localId(), participant.media());
            }
            if ("ENDED".equals(roomState)) {
                jdbc.update("""
                        UPDATE discussit_media.media_session_mapping SET desired_state = 'ENDED',
                            observed_state = 'ENDED', updated_at = ?
                        WHERE channel_id = ? AND room_epoch = ? AND desired_state <> 'ENDED'
                        """, Timestamp.from(now), channelId, epoch);
                jdbc.update("""
                        DELETE FROM discussit_media.media_source_projection
                        WHERE local_session_id IN (
                            SELECT local_session_id FROM discussit_media.media_session_mapping
                            WHERE channel_id = ? AND room_epoch = ?
                        )
                        """, channelId, epoch);
            } else {
                java.util.Set<String> present = participants.stream().map(RosterState::participantId)
                        .collect(java.util.stream.Collectors.toSet());
                for (Session session : sessionsInChannel(channelId)) {
                    if (epoch.equals(session.roomEpoch()) && !present.contains(session.participantId())
                            && shouldEndAbsentRosterSession(session)) {
                        jdbc.update("""
                                UPDATE discussit_media.media_session_mapping SET desired_state = 'ENDED',
                                    observed_state = 'ENDED', updated_at = ?
                                WHERE local_session_id = ? AND desired_state NOT IN ('PROVISIONING', 'ENDED')
                                """, Timestamp.from(now), session.localId());
                        jdbc.update("DELETE FROM discussit_media.media_source_projection WHERE local_session_id = ?",
                                session.localId());
                    }
                }
            }
        });
    }

    static boolean shouldEndAbsentRosterSession(Session session) {
        return !"PROVISIONING".equals(session.desiredState()) && !"ENDED".equals(session.desiredState());
    }

    private static BigInteger value(String value, BigInteger fallback) {
        return value == null ? fallback : new BigInteger(value);
    }

    private void replaceMediaSources(UUID localSessionId, List<MediaSource> media) {
        jdbc.update("DELETE FROM discussit_media.media_source_projection WHERE local_session_id = ?", localSessionId);
        if (media == null) return;
        for (MediaSource source : media) {
            jdbc.update("""
                    INSERT INTO discussit_media.media_source_projection
                        (local_session_id, source_id, source_kind, stream_id, media_kind, ssrc, state)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, localSessionId, source.sourceId(), source.sourceKind(), source.streamId(),
                    source.mediaKind(), source.ssrc(), source.state());
        }
    }

    public record RosterState(String participantId, String state, String capabilityVersion,
                              String leaseGeneration, Instant leaseExpiresAt, Boolean publishAudio,
                              Boolean publishVideo, List<MediaSource> media) {
    }

    public record CallbackState(String participantId, String mediaSessionId, String state,
                                String participantVersion, Boolean publishAudio, Boolean publishVideo,
                                List<MediaSource> media) {
    }

    public record MediaSource(String sourceId, String sourceKind, String streamId, String mediaKind,
                              long ssrc, String state) {
    }

    public record CapabilityOperation(Session session, UUID operationId, boolean publishAudio, boolean publishVideo) {
    }

    public record LeaseOperation(Session session, UUID operationId) {
    }

    public UUID requestCapabilityUpdate(UUID localId, boolean audio, boolean video, Instant now) {
        return transactions.execute(status -> {
            Session session = sessionById(localId).orElseThrow();
            if (session.desiredState().equals("ENDED") || session.desiredState().equals("END_REQUESTED")) return null;
            if (session.capabilityOperationId() != null
                    && session.desiredPublishAudio() == audio && session.desiredPublishVideo() == video) {
                return session.capabilityOperationId();
            }
            if (session.publishAudio() == audio && session.publishVideo() == video) return null;
            UUID operationId = UUID.randomUUID();
            jdbc.update("""
                    UPDATE discussit_media.media_operation_outbox SET completed_at = ?
                    WHERE local_session_id = ? AND operation_type = 'CAPABILITIES' AND completed_at IS NULL
                    """, Timestamp.from(now), localId);
            jdbc.update("""
                    UPDATE discussit_media.media_session_mapping SET desired_publish_audio = ?,
                        desired_publish_video = ?, capability_operation_id = ?, updated_at = ?
                    WHERE local_session_id = ?
                    """, audio, video, operationId, Timestamp.from(now), localId);
            jdbc.update("""
                    INSERT INTO discussit_media.media_operation_outbox
                        (operation_id, operation_type, channel_id, local_session_id, room_epoch,
                         publish_audio, publish_video, next_attempt_at, created_at)
                    VALUES (?, 'CAPABILITIES', ?, ?, ?, ?, ?, ?, ?)
                    """, operationId, session.channelId(), localId, session.roomEpoch(), audio, video,
                    Timestamp.from(now), Timestamp.from(now));
            return operationId;
        });
    }

    public List<CapabilityOperation> capabilityOperationsDue(Instant now) {
        return jdbc.query("""
                SELECT s.*, o.operation_id, o.publish_audio AS requested_audio, o.publish_video AS requested_video
                FROM discussit_media.media_session_mapping s
                JOIN discussit_media.media_operation_outbox o ON o.local_session_id = s.local_session_id
                WHERE o.operation_type = 'CAPABILITIES' AND o.completed_at IS NULL AND o.next_attempt_at <= ?
                  AND s.capability_operation_id = o.operation_id
                ORDER BY o.created_at
                """, (rs, row) -> new CapabilityOperation(session(rs, row),
                rs.getObject("operation_id", UUID.class), rs.getBoolean("requested_audio"),
                rs.getBoolean("requested_video")), Timestamp.from(now));
    }

    public void capabilitiesApplied(UUID localId, UUID operationId, boolean audio, boolean video,
                                    String capabilityVersion, Instant leaseExpiresAt, Instant now) {
        transactions.executeWithoutResult(status -> {
            jdbc.update("""
                    UPDATE discussit_media.media_session_mapping
                    SET publish_audio = ?, publish_video = ?, capability_version = ?, lease_expires_at = ?,
                        capability_operation_id = NULL, updated_at = ?
                    WHERE local_session_id = ? AND capability_operation_id = ?
                    """, audio, video, new BigInteger(capabilityVersion),
                    leaseExpiresAt == null ? null : Timestamp.from(leaseExpiresAt),
                    Timestamp.from(now), localId, operationId);
            jdbc.update("""
                    UPDATE discussit_media.media_operation_outbox SET completed_at = ?
                    WHERE operation_id = ?
                    """, Timestamp.from(now), operationId);
            jdbc.update("""
                    UPDATE discussit_media.media_capability_lease SET next_operation_id = ?,
                        next_renewal_at = ?, last_success_at = ? WHERE local_session_id = ?
                    """, UUID.randomUUID(), Timestamp.from(now.plusSeconds(20)), Timestamp.from(now), localId);
        });
    }

    public void capabilityOperationCancelled(UUID localId, UUID operationId, Instant now) {
        jdbc.update("""
                UPDATE discussit_media.media_session_mapping SET capability_operation_id = NULL, updated_at = ?
                WHERE local_session_id = ? AND capability_operation_id = ?
                """, Timestamp.from(now), localId, operationId);
        jdbc.update("""
                UPDATE discussit_media.media_operation_outbox SET completed_at = ?
                WHERE operation_id = ?
                """, Timestamp.from(now), operationId);
    }

    public List<LeaseOperation> leaseOperationsDue(Instant now) {
        return jdbc.query("""
                SELECT s.*, l.next_operation_id
                FROM discussit_media.media_session_mapping s
                JOIN discussit_media.media_capability_lease l ON l.local_session_id = s.local_session_id
                WHERE l.next_renewal_at <= ? AND s.desired_state IN ('PROVISIONED', 'JOINED', 'RECONNECTING')
                ORDER BY l.next_renewal_at
                """, (rs, row) -> new LeaseOperation(session(rs, row),
                rs.getObject("next_operation_id", UUID.class)), Timestamp.from(now));
    }

    public boolean hasPendingTermination(UUID localId) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM discussit_media.media_operation_outbox
                WHERE local_session_id = ? AND operation_type = 'TERMINATE' AND completed_at IS NULL
                """, Integer.class, localId);
        return count != null && count > 0;
    }

    public boolean hasPendingCapabilityUpdate(UUID localId) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM discussit_media.media_operation_outbox
                WHERE local_session_id = ? AND operation_type = 'CAPABILITIES' AND completed_at IS NULL
                """, Integer.class, localId);
        return count != null && count > 0;
    }

    public void leaseRetry(UUID localId, Instant nextAttemptAt) {
        jdbc.update("""
                UPDATE discussit_media.media_capability_lease SET next_renewal_at = ?
                WHERE local_session_id = ?
                """, Timestamp.from(nextAttemptAt), localId);
    }

    public void resetLeaseOperation(UUID localId, Instant nextAttemptAt) {
        jdbc.update("""
                UPDATE discussit_media.media_capability_lease SET next_operation_id = ?, next_renewal_at = ?
                WHERE local_session_id = ?
                """, UUID.randomUUID(), Timestamp.from(nextAttemptAt), localId);
    }

    public boolean persistCallback(PendingCallback callback, Instant now) {
        return transactions.execute(status -> {
            int inserted = jdbc.update("""
                    INSERT INTO discussit_media.media_callback_receipt(event_id, received_at)
                    VALUES (?, ?) ON CONFLICT (event_id) DO NOTHING
                    """, callback.eventId(), Timestamp.from(now));
            if (inserted == 0) return false;
            jdbc.update("""
                    INSERT INTO discussit_media.media_callback_pending
                        (event_id, streaming_room_id, room_epoch, room_version, envelope, reconcile_required,
                         required_snapshot_version, received_at)
                    VALUES (?, ?, ?, ?, CAST(? AS JSONB), ?, ?, ?)
                    """, callback.eventId(), callback.roomId(), callback.roomEpoch(), callback.roomVersion(),
                    callback.envelope(), callback.reconcileRequired(), callback.requiredVersion(),
                    Timestamp.from(now));
            Integer count = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM discussit_media.media_callback_pending
                    WHERE streaming_room_id = ? AND room_epoch = ?
                    """, Integer.class, callback.roomId(), callback.roomEpoch());
            Long bytes = jdbc.queryForObject("""
                    SELECT COALESCE(SUM(OCTET_LENGTH(envelope::text)), 0)
                    FROM discussit_media.media_callback_pending
                    WHERE streaming_room_id = ? AND room_epoch = ?
                    """, Long.class, callback.roomId(), callback.roomEpoch());
            if (count != null && count > 1000 || bytes != null && bytes > 1_048_576) {
                UUID markerId = jdbc.queryForObject("""
                        SELECT event_id FROM discussit_media.media_callback_pending
                        WHERE streaming_room_id = ? AND room_epoch = ?
                        ORDER BY room_version DESC, received_at DESC LIMIT 1
                        """, UUID.class, callback.roomId(), callback.roomEpoch());
                jdbc.update("""
                        UPDATE discussit_media.media_callback_pending
                        SET envelope = NULL, reconcile_required = TRUE,
                            required_snapshot_version = GREATEST(COALESCE(required_snapshot_version, 0), room_version)
                        WHERE event_id = ?
                        """, markerId);
                jdbc.update("""
                        DELETE FROM discussit_media.media_callback_pending
                        WHERE streaming_room_id = ? AND room_epoch = ? AND event_id <> ?
                        """, callback.roomId(), callback.roomEpoch(), markerId);
            }
            return true;
        });
    }

    public List<Room> roomsForReconciliation() {
        return jdbc.query("""
                SELECT channel_id, streaming_room_id, room_epoch, applied_version, lifecycle_state,
                       ensure_operation_id, delete_operation_id
                FROM discussit_media.media_room_mapping WHERE room_epoch IS NOT NULL AND lifecycle_state <> 'ENDED'
                """, this::room);
    }

    public boolean applyCallbackEvent(long channelId, String epoch, BigInteger version, String roomState,
                                      List<CallbackState> changes, UUID eventId, Instant now) {
        return transactions.execute(status -> {
            Room current = jdbc.query("""
                    SELECT channel_id, streaming_room_id, room_epoch, applied_version, lifecycle_state,
                           ensure_operation_id, delete_operation_id
                    FROM discussit_media.media_room_mapping WHERE channel_id = ? FOR UPDATE
                    """, this::room, channelId).stream().findFirst().orElse(null);
            if (current == null || !epoch.equals(current.roomEpoch())) return false;
            if (version.compareTo(current.appliedVersion()) <= 0) {
                jdbc.update("DELETE FROM discussit_media.media_callback_pending WHERE event_id = ?", eventId);
                return true;
            }
            if (!version.equals(current.appliedVersion().add(BigInteger.ONE))) return false;
            jdbc.update("""
                    UPDATE discussit_media.media_room_mapping SET applied_version = ?, lifecycle_state = ?, updated_at = ?
                    WHERE channel_id = ?
                    """, version, roomState, Timestamp.from(now), channelId);
            if ("ENDED".equals(roomState)) {
                jdbc.update("""
                        UPDATE discussit_media.media_session_mapping SET desired_state = 'ENDED',
                            observed_state = 'ENDED', updated_at = ?
                        WHERE channel_id = ? AND room_epoch = ? AND desired_state <> 'ENDED'
                        """, Timestamp.from(now), channelId, epoch);
                jdbc.update("""
                        DELETE FROM discussit_media.media_source_projection
                        WHERE local_session_id IN (
                            SELECT local_session_id FROM discussit_media.media_session_mapping
                            WHERE channel_id = ? AND room_epoch = ?
                        )
                        """, channelId, epoch);
            }
            for (CallbackState participant : changes) {
                Session local = sessionByParticipant(channelId, participant.participantId(), epoch).orElse(null);
                if (local == null || local.mediaSessionId() == null
                        || !local.mediaSessionId().equals(participant.mediaSessionId())) continue;
                int updated = jdbc.update("""
                        UPDATE discussit_media.media_session_mapping
                        SET observed_state = ?, participant_version = ?,
                            publish_audio = COALESCE(?, publish_audio), publish_video = COALESCE(?, publish_video),
                            desired_state = CASE WHEN ? = 'ENDED' THEN 'ENDED' ELSE desired_state END,
                            updated_at = ?
                        WHERE channel_id = ? AND streaming_participant_id = ? AND room_epoch = ?
                          AND participant_version < ?
                        """, participant.state(), new BigInteger(participant.participantVersion()),
                        participant.publishAudio(), participant.publishVideo(), participant.state(),
                        Timestamp.from(now), channelId, participant.participantId(), epoch,
                        new BigInteger(participant.participantVersion()));
                if (updated > 0) replaceMediaSources(local.localId(), participant.media());
            }
            jdbc.update("DELETE FROM discussit_media.media_callback_pending WHERE event_id = ?", eventId);
            return true;
        });
    }

    public void cleanupCallbackReceipts(Instant before) {
        jdbc.update("""
                DELETE FROM discussit_media.media_callback_receipt r
                WHERE r.received_at < ? AND NOT EXISTS (
                    SELECT 1 FROM discussit_media.media_callback_pending p WHERE p.event_id = r.event_id
                )
                """, Timestamp.from(before));
    }

    public List<PendingCallback> pendingCallbacks(String roomId, String epoch) {
        return jdbc.query("""
                        SELECT event_id, streaming_room_id, room_epoch, room_version, envelope,
                               reconcile_required, required_snapshot_version
                        FROM discussit_media.media_callback_pending
                        WHERE streaming_room_id = ? AND room_epoch = ? ORDER BY room_version
                        """, (rs, row) -> new PendingCallback(rs.getObject("event_id", UUID.class),
                        rs.getString("streaming_room_id"), rs.getString("room_epoch"),
                        rs.getBigDecimal("room_version").toBigInteger(),
                        rs.getString("envelope"), rs.getBoolean("reconcile_required"),
                        optionalBigInteger(rs, "required_snapshot_version")), roomId, epoch);
    }

    public void discardPendingCallback(UUID eventId) {
        jdbc.update("DELETE FROM discussit_media.media_callback_pending WHERE event_id = ?", eventId);
    }

    public void callbackApplied(UUID eventId, String roomId, String epoch, BigInteger version, Instant now) {
        transactions.executeWithoutResult(status -> {
            jdbc.update("""
                    UPDATE discussit_media.media_room_mapping SET applied_version = ?, updated_at = ?
                    WHERE streaming_room_id = ? AND room_epoch = ? AND applied_version < ?
                    """, version, Timestamp.from(now), roomId, epoch, version);
            jdbc.update("DELETE FROM discussit_media.media_callback_pending WHERE event_id = ?", eventId);
        });
    }

    public Optional<Room> roomByExternalIdAndEpoch(String roomId, String epoch) {
        return jdbc.query("""
                        SELECT channel_id, streaming_room_id, room_epoch, applied_version, lifecycle_state,
                               ensure_operation_id, delete_operation_id
                        FROM discussit_media.media_room_mapping
                        WHERE streaming_room_id = ? AND room_epoch = ?
                        """, this::room, roomId, epoch).stream().findFirst();
    }

    private Room room(ResultSet rs, int row) throws SQLException {
        return new Room(rs.getLong("channel_id"), rs.getString("streaming_room_id"),
                rs.getString("room_epoch"), rs.getBigDecimal("applied_version").toBigInteger(),
                rs.getString("lifecycle_state"), rs.getObject("ensure_operation_id", UUID.class),
                rs.getObject("delete_operation_id", UUID.class));
    }

    private Session session(ResultSet rs, int row) throws SQLException {
        Timestamp lease = rs.getTimestamp("lease_expires_at");
        return new Session(rs.getObject("local_session_id", UUID.class), rs.getLong("channel_id"),
                rs.getLong("user_id"), rs.getString("gateway_connection_id"),
                rs.getString("streaming_participant_id"), rs.getString("streaming_session_id"),
                rs.getString("room_epoch"), rs.getString("desired_state"), rs.getString("observed_state"),
                rs.getBoolean("publish_audio"), rs.getBoolean("publish_video"),
                rs.getBoolean("desired_publish_audio"), rs.getBoolean("desired_publish_video"),
                rs.getBigDecimal("capability_version").toBigInteger(),
                rs.getBigDecimal("credential_generation").toBigInteger(),
                rs.getBigDecimal("participant_version").toBigInteger(),
                rs.getBigDecimal("lease_generation").toBigInteger(), lease == null ? null : lease.toInstant(),
                rs.getLong("operation_generation"), rs.getString("resume_handle_hash"),
                rs.getObject("provision_operation_id", UUID.class),
                rs.getObject("credential_operation_id", UUID.class),
                rs.getObject("capability_operation_id", UUID.class),
                rs.getObject("termination_operation_id", UUID.class));
    }

    private static BigInteger optionalBigInteger(ResultSet rs, String column) throws SQLException {
        java.math.BigDecimal value = rs.getBigDecimal(column);
        return value == null ? null : value.toBigInteger();
    }
}
