package com.discussit.media;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigInteger;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MediaIntegrationStoreTest {
    private JdbcTemplate jdbc;
    private MediaIntegrationStore store;
    private MediaIntegrationStore.Room room;
    private MediaIntegrationStore.Session session;
    private final UUID localId = UUID.randomUUID();
    private final UUID terminationId = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-10-29T18:00:00Z");

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        store = new MediaIntegrationStore(jdbc, transactions);
        room = new MediaIntegrationStore.Room(5, "opaque-room", "epoch-1", BigInteger.ZERO,
                "ACTIVE", UUID.randomUUID(), null);
        session = session("PROVISIONING", null);
        doAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            if (sql.contains("FROM discussit_media.media_room_mapping")) return List.of(room);
            if (sql.contains("FROM discussit_media.media_session_mapping")) return List.of(session);
            return List.of();
        }).when(jdbc).query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Object>>any(),
                any(Object[].class));
    }

    @Test
    void rosterAbsenceDoesNotEndLocalProvisioningIntent() {
        store.applyRosterState(5, "epoch-1", BigInteger.ONE, "ACTIVE", List.of(), now);

        assertThat(MediaIntegrationStore.shouldEndAbsentRosterSession(session)).isFalse();
        verify(jdbc, never()).update(argThat(sql -> sql.contains("SET desired_state = 'ENDED'")
                && sql.contains("WHERE local_session_id = ?")), any(Object[].class));
    }

    @Test
    void rosterAbsenceEndsProvisionedSession() {
        session = session("PROVISIONED", null);

        store.applyRosterState(5, "epoch-1", BigInteger.ONE, "ACTIVE", List.of(), now);

        assertThat(MediaIntegrationStore.shouldEndAbsentRosterSession(session)).isTrue();
        verify(jdbc).update(argThat(sql -> sql.contains("SET desired_state = 'ENDED'")
                && sql.contains("WHERE local_session_id = ? AND desired_state NOT IN ('PROVISIONING', 'ENDED')")),
                any(Object[].class));
    }

    @Test
    void repeatedTerminationReusesExistingOperationAndDoesNotInsertAnotherOutboxRow() {
        session = session("END_REQUESTED", terminationId);

        UUID result = store.requestTermination(localId, now);

        assertThat(result).isEqualTo(terminationId);
        verify(jdbc).update(argThat(sql -> sql.contains("desired_state NOT IN ('END_REQUESTED', 'ENDED')")),
                any(Object[].class));
        verify(jdbc, never()).update(argThat(sql -> sql.contains("INSERT INTO discussit_media.media_operation_outbox")),
                any(Object[].class));
    }

    @Test
    void terminationRequestRepairsPendingStateWithoutOperationId() {
        session = session("END_REQUESTED", null);
        when(jdbc.update(argThat(sql -> sql.contains("termination_operation_id IS NULL")),
                any(Object[].class))).thenReturn(1);

        UUID result = store.requestTermination(localId, now);

        assertThat(result).isNotNull();
        verify(jdbc).update(argThat(sql -> sql.contains("INSERT INTO discussit_media.media_operation_outbox")),
                any(Object[].class));
    }

    @Test
    void alreadyEndedSessionWithoutTerminationOperationDoesNotInventOne() {
        session = session("ENDED", null);

        assertThat(store.requestTermination(localId, now)).isNull();
        verify(jdbc, never()).update(argThat(sql -> sql.contains("INSERT INTO discussit_media.media_operation_outbox")),
                any(Object[].class));
    }

    @Test
    void completingTerminationRetiresAllPendingTerminationRowsForTheSession() {
        store.terminationCompleted(localId, now);

        verify(jdbc).update(argThat(sql -> sql.contains("SET desired_state = 'ENDED'")
                        && sql.contains("WHERE local_session_id = ? AND desired_state <> 'ENDED'")),
                eq(Timestamp.from(now)), eq(localId));
        verify(jdbc).update(argThat(sql -> sql.contains("operation_type = 'TERMINATE'")
                        && sql.contains("completed_at IS NULL")),
        eq(Timestamp.from(now)), eq(localId));
    }

    @Test
    void terminationRetrySweepRetiresSupersededRowsAndSelectsOnlyCurrentOperation() {
        session = session("END_REQUESTED", terminationId);

        store.terminationOperationsDue(now);

        verify(jdbc).update(argThat(sql -> sql.contains("NOT EXISTS")
                && sql.contains("s.termination_operation_id = o.operation_id")
                && sql.contains("s.desired_state = 'END_REQUESTED'")),
        eq(Timestamp.from(now)));
        verify(jdbc).query(argThat(sql -> sql.contains("o.operation_id = s.termination_operation_id")
                && sql.contains("s.desired_state = 'END_REQUESTED'")),
        any(RowMapper.class), any(Object[].class));
    }

    private MediaIntegrationStore.Session session(String desiredState, UUID currentTerminationId) {
        return new MediaIntegrationStore.Session(localId, 5, 10, "gateway", "participant",
                "media-session", "epoch-1", desiredState, desiredState,
                true, true, true, true, BigInteger.ONE, BigInteger.ONE,
                BigInteger.ONE, BigInteger.ONE, now.plusSeconds(60), 1,
                "resume-hash", UUID.randomUUID(), null, null, currentTerminationId);
    }
}
