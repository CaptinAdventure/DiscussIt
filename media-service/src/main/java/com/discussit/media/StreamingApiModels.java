package com.discussit.media;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;

final class StreamingApiModels {
    private StreamingApiModels() {
    }

    record Capabilities(boolean connect, boolean publishAudio, boolean publishVideo) {
    }

    record RoomEnsure(String id, boolean created, String roomEpoch, String snapshotVersion,
                      String state, String rosterUrl) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ClientConnection(String signalingUrl, Instant tokenExpiresAt) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Participant(String participantId, String sessionId, String roomEpoch, String state,
                       Capabilities capabilities, String capabilityVersion, String leaseGeneration,
                       Instant leaseExpiresAt, String credentialGeneration, ClientConnection clientConnection) {
    }

    record CredentialIssue(String participantId, String sessionId, String roomEpoch, String state,
                           Capabilities capabilities, String capabilityVersion, String leaseGeneration,
                           Instant leaseExpiresAt, String credentialGeneration, boolean credentialAvailable,
                           ClientConnection clientConnection) {
    }

    record Lease(String sessionId, String roomEpoch, String capabilityVersion,
                 String leaseGeneration, Instant leaseExpiresAt) {
    }

    record MediaSource(String sourceId, String sourceKind, String streamId, String mediaKind,
                       long ssrc, String state) {
    }

    record RosterParticipant(String participantId, String sessionId, String state,
                             Capabilities capabilities, String capabilityVersion, String leaseGeneration,
                             Instant leaseExpiresAt, Instant stateChangedAt, List<MediaSource> media) {
    }

    record Roster(String roomId, String roomEpoch, String state, String snapshotVersion,
                  List<RosterParticipant> participants) {
    }

    record CapabilityUpdate(Capabilities capabilities, String capabilityVersion,
                            Instant leaseExpiresAt, Instant enforcementDeadline) {
    }

    record ProvisionRequest(String participantId, Capabilities capabilities) {
    }

    record CredentialRequest(String sessionId) {
    }

    record LeaseRequest(String sessionId) {
    }
}
