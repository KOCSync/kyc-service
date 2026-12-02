package com.influencer.kyc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencer.kyc.core.application.port.out.HostedKycPort;
import com.influencer.kyc.infra.didit.HostedKycProperties;
import com.influencer.kyc.infra.didit.HostedKycWebhook;
import org.junit.jupiter.api.Test;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class HostedKycWebhookTest {
    private static final String SECRET = "test-webhook-secret-for-unit-tests";
    private static final long NOW = 1800000000L;
    private final HostedKycPort sessions = mock(HostedKycPort.class);
    private final HostedKycWebhook handler = new HostedKycWebhook(
            new HostedKycProperties(true, "sandbox", "app", "workflow", SECRET, "https://example.com"),
            sessions, new ObjectMapper(), Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC));

    private byte[] payload(String environment, String status, long timestamp) {
        return ("""
                {"timestamp":%d,"created_at":%d,"application_id":"app","environment":"%s",
                 "workflow_id":"workflow","session_id":"session","webhook_type":"status.updated","status":"%s"}
                """.formatted(timestamp, timestamp - 1, environment, status)).getBytes(StandardCharsets.UTF_8);
    }

    private String sign(byte[] raw) throws Exception {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(raw));
    }

    @Test
    void validSandboxWebhookUpdatesOnlySandboxSession() throws Exception {
        var raw = payload("sandbox", "Approved", NOW);
        when(sessions.update("session", "sandbox", "APPROVED", Instant.ofEpochSecond(NOW - 1), null)).thenReturn(true);
        handler.accept(raw, sign(raw), Long.toString(NOW));
        verify(sessions).update("session", "sandbox", "APPROVED", Instant.ofEpochSecond(NOW - 1), null);
        var session = new HostedKycPort.Session(null, null, "sandbox", "session", null, "APPROVED", null);
        assertThat(session.effectiveStatus()).isEqualTo("SANDBOX_APPROVED");
    }

    @Test
    void liveApprovalStoresOnlyAHashForExistingDocumentMatching() throws Exception {
        var live = new HostedKycWebhook(new HostedKycProperties(true, "live", "app", "workflow",
                SECRET, "https://example.com", "test-document-hmac-key"),
                sessions, new ObjectMapper(), Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC));
        var json = new ObjectMapper().readTree(payload("live", "Approved", NOW));
        ((com.fasterxml.jackson.databind.node.ObjectNode) json).set("decision",
                new ObjectMapper().readTree("{\"id_verifications\":[{\"document_number\":\"TEST-DOCUMENT\"}]}"));
        var raw = new ObjectMapper().writeValueAsBytes(json);
        when(sessions.update(anyString(), anyString(), anyString(), any(), anyString())).thenReturn(true);
        live.accept(raw, sign(raw), Long.toString(NOW));
        var hash = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(sessions).update(eq("session"), eq("live"), eq("APPROVED"),
                eq(Instant.ofEpochSecond(NOW - 1)), hash.capture());
        assertThat(hash.getValue()).matches("[a-f0-9]{64}").doesNotContain("TEST-DOCUMENT");
    }

    @Test
    void canonicalV2SignatureIsAcceptedWithoutRawSignature() throws Exception {
        var raw = payload("sandbox", "Approved", NOW);
        var canonicalMapper = new ObjectMapper()
                .configure(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
        var canonical = canonicalMapper.writeValueAsBytes(canonicalMapper.readValue(raw, java.util.TreeMap.class));
        when(sessions.update("session", "sandbox", "APPROVED", Instant.ofEpochSecond(NOW - 1), null)).thenReturn(true);
        handler.acceptSigned(raw, null, sign(canonical), Long.toString(NOW));
        verify(sessions).update("session", "sandbox", "APPROVED", Instant.ofEpochSecond(NOW - 1), null);
    }

    @Test
    void tamperingWithDecisionIsRejected() throws Exception {
        var raw = payload("sandbox", "Declined", NOW);
        var tampered = payload("sandbox", "Approved", NOW);
        assertThatThrownBy(() -> handler.accept(tampered, sign(raw), Long.toString(NOW)))
                .isInstanceOf(SecurityException.class);
        verifyNoInteractions(sessions);
    }

    @Test
    void staleSignedEventIsRejected() throws Exception {
        var raw = payload("sandbox", "Approved", NOW - 301);
        assertThatThrownBy(() -> handler.accept(raw, sign(raw), Long.toString(NOW - 301)))
                .isInstanceOf(SecurityException.class);
        verifyNoInteractions(sessions);
    }

    @Test
    void environmentMismatchIsRejected() throws Exception {
        var raw = payload("live", "Approved", NOW);
        assertThatThrownBy(() -> handler.accept(raw, sign(raw), Long.toString(NOW)))
                .isInstanceOf(SecurityException.class);
        verifyNoInteractions(sessions);
    }

    @Test
    void unknownSessionRequestsRetryInsteadOfGrantingApproval() throws Exception {
        var raw = payload("sandbox", "Approved", NOW);
        assertThatThrownBy(() -> handler.accept(raw, sign(raw), Long.toString(NOW)))
                .isInstanceOf(IllegalStateException.class);
    }
}
