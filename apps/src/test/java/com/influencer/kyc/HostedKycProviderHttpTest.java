package com.influencer.kyc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencer.kyc.core.domain.exception.HostedKycUnavailableException;
import com.influencer.kyc.infra.didit.DiditProperties;
import com.influencer.kyc.infra.didit.HostedKycProperties;
import com.influencer.kyc.infra.didit.HostedKycProvider;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;

class HostedKycProviderHttpTest {
    private static final String KEY = "synthetic-api-key-for-http-tests";
    private static final Instant NOW = Instant.parse("2026-12-02T08:00:00Z");
    private HttpServer server;
    private HostedKycProvider provider;
    private final AtomicReference<JsonNode> request = new AtomicReference<>();
    private final AtomicReference<String> apiKeyHeader = new AtomicReference<>();
    private final AtomicReference<String> requestMethod = new AtomicReference<>();
    private final AtomicReference<String> contentLength = new AtomicReference<>();
    private final AtomicReference<String> transferEncoding = new AtomicReference<>();
    private final AtomicInteger requestBytes = new AtomicInteger();
    private final AtomicReference<String> response = new AtomicReference<>();
    private int responseStatus;
    private String responseSessionId;
    private final AtomicReference<String> lookupResponse = new AtomicReference<>();
    private final AtomicReference<String> decisionResponse = new AtomicReference<>();
    private final AtomicReference<String> lookupQuery = new AtomicReference<>();
    private final AtomicInteger postCount = new AtomicInteger();
    private int lookupStatus;

    @BeforeEach
    void setUp() throws Exception {
        responseStatus = 201;
        lookupStatus = 200;
        lookupResponse.set("{\"count\":0,\"next\":null,\"results\":[]}");
        postCount.set(0);
        responseSessionId = UUID.randomUUID().toString();
        response.set("{\"session_id\":\"" + responseSessionId + "\",\"url\":\"https://verify.didit.me/session/synthetic\",\"status\":\"Not Started\",\"expires_at\":\"2026-12-30T08:00:00Z\"}");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v3/sessions/", exchange -> {
            lookupQuery.set(exchange.getRequestURI().getRawQuery());
            byte[] bytes = lookupResponse.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(lookupStatus, bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.createContext("/v3/session/", exchange -> {
            if ("GET".equals(exchange.getRequestMethod())) {
                byte[] bytes = decisionResponse.get().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var output = exchange.getResponseBody()) { output.write(bytes); }
                return;
            }
            postCount.incrementAndGet();
            requestMethod.set(exchange.getRequestMethod());
            apiKeyHeader.set(exchange.getRequestHeaders().getFirst("x-api-key"));
            byte[] sent = exchange.getRequestBody().readAllBytes();
            requestBytes.set(sent.length);
            contentLength.set(exchange.getRequestHeaders().getFirst("Content-Length"));
            transferEncoding.set(exchange.getRequestHeaders().getFirst("Transfer-Encoding"));
            request.set(new ObjectMapper().readTree(sent));
            byte[] bytes = response.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.getResponseHeaders().set("X-Request-ID", "f4bfdb30-073a-406d-a86c-aadeb5670001");
            exchange.sendResponseHeaders(responseStatus, bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.start();
        provider = new HostedKycProvider(new DiditProperties("http://127.0.0.1:" + server.getAddress().getPort(), KEY),
                new HostedKycProperties(true, "sandbox", "synthetic-app", "synthetic-workflow",
                        "synthetic-webhook-secret", "https://example.com/kyc/complete"),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterEach
    void stop() { if (server != null) server.stop(0); }

    @Test
    void mapsCreateRequestAndProviderResponseUsingDocumentedV3Contract() {
        UUID reservation = UUID.randomUUID();
        var created = provider.create(reservation);
        assertThat(requestMethod.get()).isEqualTo("POST");
        assertThat(requestBytes.get()).isPositive();
        assertThat(contentLength.get()).isEqualTo(Integer.toString(requestBytes.get()));
        assertThat(transferEncoding.get()).isNull();
        assertThat(apiKeyHeader.get()).isEqualTo(KEY);
        assertThat(request.get().path("workflow_id").asText()).isEqualTo("synthetic-workflow");
        assertThat(request.get().path("vendor_data").asText()).isEqualTo(reservation.toString());
        assertThat(request.get().path("callback").asText()).isEqualTo("https://example.com/kyc/complete");
        assertThat(request.get().has("session_expiration_time")).isFalse();
        assertThat(request.get().path("language").asText()).isEqualTo("vi");
        assertThat(created.url()).isEqualTo("https://verify.didit.me/session/synthetic");
        assertThat(created.sessionId()).isEqualTo(responseSessionId);
        assertThat(created.expiresAt()).isEqualTo(NOW.plusSeconds(2419200));
    }

    @Test
    void providerErrorDoesNotExposeKeyOrResponseBody() {
        responseStatus = 401;
        response.set("{\"detail\":\"" + KEY + " private-provider-response\"}");
        assertThatThrownBy(() -> provider.create(UUID.randomUUID())).isInstanceOf(IllegalStateException.class)
                .hasNoCause().hasMessageNotContaining(KEY).hasMessageNotContaining("private-provider-response");
    }

    @Test
    void unexpectedVerificationHostIsRejected() {
        response.set("{\"session_id\":\"" + UUID.randomUUID() + "\",\"url\":\"https://example.com/session/test\"}");
        assertThatThrownBy(() -> provider.create(UUID.randomUUID())).isInstanceOf(IllegalStateException.class);
    }

    private void found(UUID reservation) {
        lookupResponse.set("{\"count\":1,\"next\":null,\"results\":[{\"session_id\":\"" + responseSessionId
                + "\",\"vendor_data\":\"" + reservation + "\"}]}");
        decisionResponse.set("""
                {"session_id":"%s","vendor_data":"%s","workflow_id":"synthetic-workflow",
                 "status":"In Progress","session_url":"https://verify.didit.me/session/recovered",
                 "expires_at":"2026-12-03T08:00:00Z"}
                """.formatted(responseSessionId, reservation));
    }

    @Test
    void recoveryFindsOriginalSessionWithoutAnotherCreate() {
        UUID reservation = UUID.randomUUID();
        found(reservation);
        var recovered = provider.recover(reservation);
        assertThat(recovered.sessionId()).isEqualTo(responseSessionId);
        assertThat(recovered.status()).isEqualTo("IN_PROGRESS");
        assertThat(recovered.expiresAt()).isEqualTo(NOW.plusSeconds(86400));
        assertThat(lookupQuery.get()).contains("vendor_data=" + reservation, "workflow_id=synthetic-workflow", "limit=2");
        assertThat(postCount.get()).isZero();
    }

    @Test
    void successfulEmptyLookupRetriesWithSameVendorData() {
        UUID reservation = UUID.randomUUID();
        provider.recover(reservation);
        assertThat(postCount.get()).isEqualTo(1);
        assertThat(request.get().path("vendor_data").asText()).isEqualTo(reservation.toString());
    }

    @Test
    void failedOrIncompleteLookupNeverCreatesAnotherSession() {
        for (String body : new String[]{"{}", "{\"count\":0,\"results\":[]}",
                "{\"count\":0,\"next\":\"https://attacker.example\",\"results\":[]}",
                "{\"count\":2,\"next\":null,\"results\":[{},{}]}"}) {
            lookupResponse.set(body);
            assertThatThrownBy(() -> provider.recover(UUID.randomUUID())).isInstanceOf(IllegalStateException.class);
        }
        lookupStatus = 401;
        lookupResponse.set("{\"detail\":\"" + KEY + "\"}");
        assertThatThrownBy(() -> provider.recover(UUID.randomUUID())).isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining(KEY).hasNoCause();
        assertThat(postCount.get()).isZero();
    }

    @Test
    void mismatchedWorkflowOrVendorCannotBeAttachedThroughRecovery() {
        UUID reservation = UUID.randomUUID();
        found(reservation);
        decisionResponse.set(decisionResponse.get().replace("synthetic-workflow", "other-workflow"));
        assertThatThrownBy(() -> provider.recover(reservation)).isInstanceOf(IllegalStateException.class);
        found(reservation);
        decisionResponse.set(decisionResponse.get().replace(reservation.toString(), UUID.randomUUID().toString()));
        assertThatThrownBy(() -> provider.recover(reservation)).isInstanceOf(IllegalStateException.class);
        assertThat(postCount.get()).isZero();
    }

    @Test
    void terminalRecoveryDoesNotGrantApprovalWithoutSignedWebhook() {
        UUID reservation = UUID.randomUUID();
        found(reservation);
        decisionResponse.set(decisionResponse.get().replace("In Progress", "Approved"));
        var recovered = provider.recover(reservation);
        assertThat(recovered.status()).isEqualTo("AWAITING_WEBHOOK");
        assertThat(recovered.url()).isNull();
        assertThat(postCount.get()).isZero();
    }

    @Test
    void recoveryMatchesStatusWithSharedMapperIgnoringCaseAndWhitespace() {
        UUID reservation = UUID.randomUUID();
        found(reservation);
        decisionResponse.set(decisionResponse.get().replace("\"In Progress\"", "\"  AWAITING   user \""));
        assertThat(provider.recover(reservation).status()).isEqualTo("AWAITING_USER");
        decisionResponse.set(decisionResponse.get().replace("\"  AWAITING   user \"", "\"KYC Expired\""));
        assertThat(provider.recover(reservation).status()).isEqualTo("KYC_EXPIRED");
    }

    @Test
    void recoveryWithUnknownStatusFailsWithoutCreatingAnotherSession() {
        UUID reservation = UUID.randomUUID();
        found(reservation);
        decisionResponse.set(decisionResponse.get().replace("In Progress", "Pending Something"));
        assertThatThrownBy(() -> provider.recover(reservation)).isInstanceOf(IllegalStateException.class);
        assertThat(postCount.get()).isZero();
    }

    @Test
    void fetchDecisionReturnsRawStatusAndDocumentNumberForReconciliation() {
        UUID reservation = UUID.randomUUID();
        found(reservation);
        decisionResponse.set(decisionResponse.get().replace("\"status\":\"In Progress\"",
                "\"status\":\"Approved\",\"id_verifications\":[{\"document_number\":\"012345678901\"}]"));
        var remote = provider.fetchDecision(responseSessionId, reservation);
        assertThat(remote.sessionId()).isEqualTo(responseSessionId);
        assertThat(remote.status()).isEqualTo("Approved");
        assertThat(remote.documentNumber()).isEqualTo("012345678901");
        assertThat(remote.toString()).doesNotContain("012345678901");
        assertThat(postCount.get()).isZero();
    }

    @Test
    void fetchDecisionReadsNestedDecisionDocumentNumberAndToleratesMissingStatus() {
        UUID reservation = UUID.randomUUID();
        found(reservation);
        decisionResponse.set(decisionResponse.get().replace("\"status\":\"In Progress\",",
                "\"decision\":{\"id_verifications\":[{\"document_number\":\"C0123\"}]},"));
        var remote = provider.fetchDecision(responseSessionId, reservation);
        assertThat(remote.status()).isNull();
        assertThat(remote.documentNumber()).isEqualTo("C0123");
    }

    @Test
    void fetchDecisionRejectsMismatchedVendorWorkflowOrInvalidSessionId() {
        UUID reservation = UUID.randomUUID();
        found(reservation);
        assertThatThrownBy(() -> provider.fetchDecision(responseSessionId, UUID.randomUUID()))
                .isInstanceOf(HostedKycUnavailableException.class);
        decisionResponse.set(decisionResponse.get().replace("synthetic-workflow", "other-workflow"));
        assertThatThrownBy(() -> provider.fetchDecision(responseSessionId, reservation))
                .isInstanceOf(HostedKycUnavailableException.class);
        assertThatThrownBy(() -> provider.fetchDecision("not-a-uuid", reservation))
                .isInstanceOf(HostedKycUnavailableException.class);
    }

    @Test
    void expiredRecoveredLinkCanBeRenewedRatherThanRedirectingToAnExpiredUrl() {
        UUID reservation = UUID.randomUUID();
        found(reservation);
        decisionResponse.set(decisionResponse.get().replace("2026-12-03T08:00:00Z", "2026-12-01T08:00:00Z"));
        var recovered = provider.recover(reservation);
        assertThat(recovered.status()).isEqualTo("EXPIRED");
        assertThat(recovered.url()).isNull();
        assertThat(postCount.get()).isZero();
    }

    @Test
    void persistsActualWorkflowExpiryInsteadOfAssuming28Days() {
        response.set(response.get().replace("2026-12-30T08:00:00Z", "2026-12-09T08:00:00Z"));
        assertThat(provider.create(UUID.randomUUID()).expiresAt()).isEqualTo(NOW.plusSeconds(604800));
    }

    @Test
    void refusesMissingOrExpiredProviderExpiry() {
        response.set(response.get().replace(",\"expires_at\":\"2026-12-30T08:00:00Z\"", ""));
        assertThatThrownBy(() -> provider.create(UUID.randomUUID())).isInstanceOf(IllegalStateException.class);
        response.set("{\"session_id\":\"" + responseSessionId + "\",\"url\":\"https://verify.didit.me/session/synthetic\",\"expires_at\":\"2026-12-01T08:00:00Z\"}");
        assertThatThrownBy(() -> provider.create(UUID.randomUUID())).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void diagnosesRejectedWorkflowWithTheSameKeyAndKeepsProviderBodyOutOfLogs() {
        UUID applicationId = UUID.randomUUID();
        UUID workflowId = UUID.randomUUID();
        UUID reservationId = UUID.randomUUID();
        var diagnosticKey = new AtomicReference<String>();
        var diagnosticMethod = new AtomicReference<String>();
        server.createContext("/v3/workflows/" + workflowId + "/", exchange -> {
            diagnosticKey.set(exchange.getRequestHeaders().getFirst("x-api-key"));
            diagnosticMethod.set(exchange.getRequestMethod());
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        provider = new HostedKycProvider(new DiditProperties("http://127.0.0.1:" + server.getAddress().getPort(), KEY),
                new HostedKycProperties(true, "sandbox", applicationId.toString(), workflowId.toString(),
                        "synthetic-webhook-secret", "https://example.com/kyc/complete"),
                Clock.fixed(NOW, ZoneOffset.UTC));
        responseStatus = 400;
        response.set("{\"detail\":[{\"loc\":[\"body\",\"workflow_id\"],\"type\":\"validation_error\","
                + "\"msg\":\"No published version for private-provider-message https://secret.invalid/hidden\","
                + "\"input\":\"secret-input\"}]}");
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(HostedKycProvider.class);
        var events = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        try {
            assertThatThrownBy(() -> provider.create(reservationId)).isInstanceOf(IllegalStateException.class).hasNoCause();
            assertThat(diagnosticMethod.get()).isEqualTo("GET");
            assertThat(diagnosticKey.get()).isEqualTo(apiKeyHeader.get()).isEqualTo(KEY);
            assertThat(postCount.get()).isEqualTo(1);
            assertThat(events.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains("applicationId=" + applicationId, "workflowId=" + workflowId,
                            "reservation=" + reservationId, "lookupHttpStatus=404", "workflowRejection=NOT_PUBLISHED",
                            "providerCode=validation error", "workflowMessage=no published version for [redacted]",
                            "createRequestId=f4bfdb30-073a-406d-a86c-aadeb5670001"));
            assertThat(events.list).allSatisfy(event -> assertThat(event.getFormattedMessage())
                    .doesNotContain(KEY, "private-provider-message", "secret.invalid", "secret-input"));
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
    }

    @Test
    void logsOnlyAllowedValidationFieldNamesWithoutSecretsOrUrls() {
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(HostedKycProvider.class);
        var events = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        try {
            responseStatus = 400;
            response.set("{\"callback\":[\"" + KEY + " https://verify.didit.me/session/private-token\"],\"untrusted-key\":\"private-value\"}");
            assertThatThrownBy(() -> provider.create(UUID.randomUUID())).isInstanceOf(IllegalStateException.class).hasNoCause();
            assertThat(events.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains("httpStatus=400", "rejectedFields=[callback]"));
            assertThat(events.list).allSatisfy(event -> assertThat(event.getFormattedMessage())
                    .doesNotContain(KEY, "private-token", "private-value", "untrusted-key"));
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
    }
}
