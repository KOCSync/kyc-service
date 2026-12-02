package com.influencer.kyc.infra.didit;

import com.fasterxml.jackson.databind.JsonNode;
import com.influencer.kyc.core.application.port.out.HostedKycProviderPort;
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
import java.util.Map;
import java.util.UUID;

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
            var body = client.post().uri("/v3/session/").body(Map.of(
                    "workflow_id", properties.workflowId(),
                    "vendor_data", reservationId.toString(),
                    "callback", properties.callbackUrl(),
                    "callback_method", "initiator",
                    "session_expiration_time", SESSION_LIFETIME.toSeconds(),
                    "language", "vi")).retrieve().body(JsonNode.class);
            if (body == null) throw new IllegalStateException();
            String sessionId = body.path("session_id").asText();
            UUID.fromString(sessionId);
            URI url = URI.create(body.path("url").asText());
            if (!"https".equals(url.getScheme()) || !"verify.didit.me".equals(url.getHost())) {
                throw new IllegalStateException();
            }
            log.info("Didit session created environment={} reservation={} session={}",
                    properties.environment(), reservationId, sessionId);
            return new Created(sessionId, url.toString(), requestedAt.plus(SESSION_LIFETIME));
        } catch (RuntimeException failure) {
            // Provider exceptions may include personal details or a signed session URL.
            int status = failure instanceof RestClientResponseException http ? http.getStatusCode().value() : 0;
            log.warn("Didit create failed environment={} reservation={} httpStatus={} failureType={}",
                    properties.environment(), reservationId, status, failure.getClass().getSimpleName());
            throw new IllegalStateException("Không khởi tạo được phiên KYC. Vui lòng kiểm tra lại sau.");
        }
    }
}
