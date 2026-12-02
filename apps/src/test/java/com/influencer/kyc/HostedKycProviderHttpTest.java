package com.influencer.kyc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import static org.assertj.core.api.Assertions.*;

class HostedKycProviderHttpTest {
    private static final String KEY = "synthetic-api-key-for-http-tests";
    private static final Instant NOW = Instant.parse("2026-12-02T08:00:00Z");
    private HttpServer server;
    private HostedKycProvider provider;
    private final AtomicReference<JsonNode> request = new AtomicReference<>();
    private final AtomicReference<String> apiKeyHeader = new AtomicReference<>();
    private final AtomicReference<String> requestMethod = new AtomicReference<>();
    private final AtomicReference<String> response = new AtomicReference<>();
    private int responseStatus;
    private String responseSessionId;

    @BeforeEach
    void setUp() throws Exception {
        responseStatus = 201;
        responseSessionId = UUID.randomUUID().toString();
        response.set("{\"session_id\":\"" + responseSessionId + "\",\"url\":\"https://verify.didit.me/session/synthetic\",\"status\":\"Not Started\"}");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v3/session/", exchange -> {
            requestMethod.set(exchange.getRequestMethod());
            apiKeyHeader.set(exchange.getRequestHeaders().getFirst("x-api-key"));
            request.set(new ObjectMapper().readTree(exchange.getRequestBody()));
            byte[] bytes = response.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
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
        assertThat(apiKeyHeader.get()).isEqualTo(KEY);
        assertThat(request.get().path("workflow_id").asText()).isEqualTo("synthetic-workflow");
        assertThat(request.get().path("vendor_data").asText()).isEqualTo(reservation.toString());
        assertThat(request.get().path("callback").asText()).isEqualTo("https://example.com/kyc/complete");
        assertThat(request.get().path("session_expiration_time").asLong()).isEqualTo(2419200);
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
}
