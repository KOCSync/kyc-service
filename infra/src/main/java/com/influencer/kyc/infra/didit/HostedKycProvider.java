package com.influencer.kyc.infra.didit;

import com.fasterxml.jackson.databind.JsonNode;
import com.influencer.kyc.core.application.port.out.HostedKycProviderPort;
import com.influencer.kyc.core.domain.exception.HostedKycUnavailableException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.MediaType;

@Component
@ConditionalOnProperty(name = "app.didit.hosted.enabled", havingValue = "true")
public class HostedKycProvider implements HostedKycProviderPort {
    private static final Logger log = LoggerFactory.getLogger(HostedKycProvider.class);
    private static final Duration SESSION_LIFETIME = Duration.ofDays(28);
    private final RestClient client;
    private final HostedKycProperties properties;
    private final Clock clock;

    public HostedKycProvider(DiditProperties api, HostedKycProperties properties, Clock clock) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        factory.setReadTimeout(Duration.ofSeconds(20));
        client = RestClient.builder().baseUrl(api.baseUrl()).defaultHeader("x-api-key", api.apiKey())
                .requestFactory(factory).build();
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public Created create(UUID reservationId) {
        var requestedAt = clock.instant();
        try {
            var body = client.post().uri("/v3/session/").contentType(MediaType.APPLICATION_JSON).body(Map.of(
                    "workflow_id", properties.workflowId(),
                    "vendor_data", reservationId.toString(),
                    "callback", properties.callbackUrl(),
                    "callback_method", "initiator",
                    "session_expiration_time", SESSION_LIFETIME.toSeconds(),
                    "language", "vi")).retrieve().body(JsonNode.class);
            if (body == null) throw new IllegalStateException();
            if (body.hasNonNull("vendor_data") && !reservationId.toString().equals(body.path("vendor_data").asText())) {
                throw new IllegalStateException();
            }
            if (body.hasNonNull("workflow_id") && !properties.workflowId().equals(body.path("workflow_id").asText())) {
                throw new IllegalStateException();
            }
            String sessionId = body.path("session_id").asText();
            UUID.fromString(sessionId);
            String url = verificationUrl(body.path("url").asText());
            log.info("Didit session created environment={} reservation={} session={}",
                    properties.environment(), reservationId, sessionId);
            Instant expires = body.hasNonNull("expires_at") ? Instant.parse(body.path("expires_at").asText()) : requestedAt.plus(SESSION_LIFETIME);
            return new Created(sessionId, url, expires);
        } catch (RuntimeException failure) {
            // Provider exceptions may include personal details or a signed session URL.
            int status = failure instanceof RestClientResponseException http ? http.getStatusCode().value() : 0;
            log.warn("Didit create failed environment={} reservation={} httpStatus={} failureType={}",
                    properties.environment(), reservationId, status, failure.getClass().getSimpleName());
            throw new HostedKycUnavailableException();
        }
    }

    @Override
    public Created recover(UUID reservationId) {
        try {
            // Exact vendor_data filter spans workflow versions. Never follow a provider-supplied next URL.
            JsonNode page = client.get().uri(builder -> builder.path("/v3/sessions/")
                    .queryParam("vendor_data", reservationId.toString())
                    .queryParam("workflow_id", properties.workflowId()).queryParam("limit", 2).build())
                    .retrieve().body(JsonNode.class);
            if (page == null || !page.path("results").isArray() || !page.path("count").isIntegralNumber()
                    || !page.has("next") || !page.path("next").isNull()
                    || page.path("results").size() > 1 || page.path("count").asInt() != page.path("results").size()) {
                throw new IllegalStateException();
            }
            if (page.path("results").isEmpty()) {
                // Didit deduplicates unfinished sessions by vendor_data on the configured workflow.
                // Keep this reservation ID even if the retry response is lost again.
                log.info("Didit recovery lookup empty environment={} reservation={}", properties.environment(), reservationId);
                return create(reservationId);
            }
            JsonNode match = page.path("results").get(0);
            if (!reservationId.toString().equals(match.path("vendor_data").asText())) throw new IllegalStateException();
            String sessionId = match.path("session_id").asText();
            UUID.fromString(sessionId);
            JsonNode remote = client.get().uri("/v3/session/{id}/decision/", sessionId).retrieve().body(JsonNode.class);
            if (remote == null || !sessionId.equals(remote.path("session_id").asText())
                    || !reservationId.toString().equals(remote.path("vendor_data").asText())
                    || !properties.workflowId().equals(remote.path("workflow_id").asText())
                    || (remote.hasNonNull("application_id") && !properties.applicationId().equals(remote.path("application_id").asText()))
                    || (remote.hasNonNull("environment") && !properties.environment().equals(remote.path("environment").asText()))) {
                throw new IllegalStateException();
            }
            Instant expires = Instant.parse(remote.path("expires_at").asText());
            String status = remote.path("status").asText().toUpperCase(java.util.Locale.ROOT).replace(' ', '_');
            Set<String> active = Set.of("NOT_STARTED", "IN_PROGRESS", "AWAITING_USER", "RESUBMITTED");
            Set<String> terminal = Set.of("APPROVED", "DECLINED", "IN_REVIEW", "EXPIRED", "ABANDONED", "KYC_EXPIRED");
            if (!active.contains(status) && !terminal.contains(status)) throw new IllegalStateException();
            // Recovery only restores the link. Final decisions must still come from a validated webhook.
            boolean expiredActiveLink = active.contains(status) && !expires.isAfter(clock.instant());
            String url = active.contains(status) && !expiredActiveLink ? verificationUrl(remote.path("session_url").asText()) : null;
            String restoredStatus = expiredActiveLink ? "EXPIRED"
                    : active.contains(status) || Set.of("EXPIRED", "ABANDONED", "KYC_EXPIRED").contains(status)
                    ? status : "AWAITING_WEBHOOK";
            log.info("Didit session recovered environment={} reservation={} session={} status={}",
                    properties.environment(), reservationId, sessionId, restoredStatus);
            return new Created(sessionId, url, expires, restoredStatus);
        } catch (HostedKycUnavailableException alreadySanitized) {
            throw alreadySanitized;
        } catch (RuntimeException failure) {
            int status = failure instanceof RestClientResponseException http ? http.getStatusCode().value() : 0;
            log.warn("Didit recovery failed environment={} reservation={} httpStatus={} failureType={}",
                    properties.environment(), reservationId, status, failure.getClass().getSimpleName());
            throw new HostedKycUnavailableException();
        }
    }

    private String verificationUrl(String value) {
        URI url = URI.create(value);
        if (!"https".equals(url.getScheme()) || !"verify.didit.me".equals(url.getHost())
                || url.getUserInfo() != null || (url.getPort() != -1 && url.getPort() != 443)) {
            throw new IllegalStateException();
        }
        return url.toString();
    }
}
