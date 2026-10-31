package com.discussit.media;

import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;

import static com.discussit.media.StreamingApiModels.*;

@Component
public class StreamingServerClient {
    private final RestClient client;
    private final StreamingServerProperties properties;

    public StreamingServerClient(RestClient.Builder builder, StreamingServerProperties properties) {
        this.client = builder.build();
        this.properties = properties;
    }

    public RoomEnsure ensureRoom(String roomId, String previousEpoch, String operationKey) {
        return exchange(() -> client.put().uri(path("/v1/rooms/{roomId}", roomId))
                .header("X-Api-Key", requireApiKey())
                .header("Idempotency-Key", operationKey)
                .headers(headers -> {
                    if (previousEpoch != null) headers.set("If-Room-Epoch", previousEpoch);
                })
                .body(new java.util.LinkedHashMap<>())
                .retrieve().body(RoomEnsure.class));
    }

    public String deleteRoom(String roomId, String roomEpoch, String operationKey) {
        return exchange(() -> client.delete().uri(path("/v1/rooms/{roomId}", roomId))
                .header("X-Api-Key", requireApiKey())
                .header("If-Room-Epoch", roomEpoch)
                .header("Idempotency-Key", operationKey)
                .retrieve().body(String.class));
    }

    public Participant provision(String roomId, String epoch, String operationKey, String participantId,
                                 Capabilities capabilities) {
        return exchange(() -> client.post().uri(path("/v1/rooms/{roomId}/participants", roomId))
                .header("X-Api-Key", requireApiKey())
                .header("If-Room-Epoch", epoch)
                .header("Idempotency-Key", operationKey)
                .body(new ProvisionRequest(participantId, capabilities))
                .retrieve().body(Participant.class));
    }

    public CredentialIssue issueCredentials(String roomId, String epoch, String participantId,
                                            String sessionId, String operationKey) {
        return exchange(() -> client.post().uri(path("/v1/rooms/{roomId}/participants/{participantId}/credentials",
                        roomId, participantId))
                .header("X-Api-Key", requireApiKey())
                .header("If-Room-Epoch", epoch)
                .header("Idempotency-Key", operationKey)
                .body(new CredentialRequest(sessionId))
                .retrieve().body(CredentialIssue.class));
    }

    public Lease renewLease(String roomId, String epoch, String participantId, String capabilityVersion,
                           String sessionId, String operationKey) {
        return exchange(() -> client.post().uri(path("/v1/rooms/{roomId}/participants/{participantId}/lease",
                        roomId, participantId))
                .header("X-Api-Key", requireApiKey())
                .header("If-Room-Epoch", epoch)
                .header("If-Match", "\"" + capabilityVersion + "\"")
                .header("Idempotency-Key", operationKey)
                .body(new LeaseRequest(sessionId))
                .retrieve().body(Lease.class));
    }

    public Roster roster(String roomId, String roomEpoch, String minimumVersion) {
        String uri = path("/v1/rooms/{roomId}/roster", roomId)
                + (minimumVersion == null ? "" : "?minVersion=" +
                UriUtils.encodeQueryParam(minimumVersion, StandardCharsets.UTF_8));
        return exchange(() -> client.get().uri(uri)
                .headers(headers -> {
                    headers.set("X-Api-Key", requireApiKey());
                    if (roomEpoch != null) headers.set("If-Room-Epoch", roomEpoch);
                })
                .retrieve().body(Roster.class));
    }

    public CapabilityUpdate updateCapabilities(String roomId, String epoch, String participantId,
                                               String capabilityVersion, String operationKey,
                                               Capabilities capabilities) {
        return exchange(() -> client.patch().uri(path(
                        "/v1/rooms/{roomId}/participants/{participantId}/capabilities", roomId, participantId))
                .header("X-Api-Key", requireApiKey())
                .header("If-Room-Epoch", epoch)
                .header("If-Match", "\"" + capabilityVersion + "\"")
                .header("Idempotency-Key", operationKey)
                .body(capabilities)
                .retrieve().body(CapabilityUpdate.class));
    }

    public void terminateParticipant(String roomId, String epoch, String participantId,
                                    String sessionId, String operationKey) {
        exchange(() -> {
            client.delete().uri(path("/v1/rooms/{roomId}/participants/{participantId}", roomId, participantId))
                    .header("X-Api-Key", requireApiKey())
                    .header("If-Room-Epoch", epoch)
                    .header("If-Session-Id", sessionId)
                    .header("Idempotency-Key", operationKey)
                    .retrieve().toBodilessEntity();
            return null;
        });
    }

    private String requireApiKey() {
        if (properties.apiBaseUrl() == null || properties.apiBaseUrl().isBlank()) {
            throw new StreamingApiException("UNAVAILABLE");
        }
        if (properties.apiKey() == null || properties.apiKey().isBlank()) {
            throw new StreamingApiException("UNAVAILABLE");
        }
        return properties.apiKey();
    }

    private String path(String template, Object... values) {
        requireApiKey();
        String encoded = template;
        for (Object value : values) {
            encoded = encoded.replaceFirst("\\{[^}]+}", java.util.regex.Matcher.quoteReplacement(
                    UriUtils.encodePathSegment(String.valueOf(value), StandardCharsets.UTF_8)));
        }
        return properties.apiBaseUrl() + encoded;
    }

    private static <T> T exchange(java.util.concurrent.Callable<T> call) {
        try {
            return call.call();
        } catch (RestClientResponseException e) {
            HttpStatusCode status = e.getStatusCode();
            if (status.value() == 409) throw new StreamingApiException("VOICE_STALE");
            if (status.value() == 403) throw new StreamingApiException("FORBIDDEN");
            if (status.value() == 404) throw new StreamingApiException("VOICE_NOT_FOUND");
            if (status.value() == 410) throw new StreamingApiException("VOICE_SESSION_EXPIRED");
            if (status.value() == 429) throw new StreamingApiException("RATE_LIMITED");
            throw new StreamingApiException("UNAVAILABLE");
        } catch (StreamingApiException e) {
            throw e;
        } catch (Exception e) {
            throw new StreamingApiException("UNAVAILABLE");
        }
    }

    public static final class StreamingApiException extends RuntimeException {
        private final String code;

        public StreamingApiException(String code) {
            super(code);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
