package com.influencer.kyc.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.influencer.kyc.api.web.DiditWebhookController;
import com.influencer.kyc.api.web.error.GlobalExceptionHandler;
import com.influencer.kyc.core.application.port.in.HostedKycWebhookUseCase;
import com.influencer.kyc.core.application.port.out.HostedKycPort;
import com.influencer.kyc.infra.didit.HostedKycProperties;
import com.influencer.kyc.infra.didit.HostedKycWebhook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Kiểm tra dữ liệu request đầu vào của POST /api/v1/kyc/webhooks/didit với HostedKycWebhook thật
 * (HMAC bằng secret giả, đồng hồ cố định, HostedKycPort mock) — không gọi Didit.
 */
class DiditWebhookRequestTest {

    private static final String URL = "/api/v1/kyc/webhooks/didit";
    private static final String SECRET = "fake-webhook-secret-for-request-tests";
    private static final String DOC_KEY = "fake-document-hmac-key";
    private static final long NOW = 1800000000L;
    private static final ObjectMapper JSON = new ObjectMapper();

    private HostedKycPort sessions;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        sessions = mock(HostedKycPort.class);
        when(sessions.update(anyString(), anyString(), anyString(), any(), any())).thenReturn(true);
        mvc = build("sandbox");
    }

    private MockMvc build(String environment) {
        var handler = new HostedKycWebhook(new HostedKycProperties(true, environment, "app-test", "wf-test",
                SECRET, "https://callback.example.test", DOC_KEY), sessions, JSON,
                Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC));
        var beans = new StaticListableBeanFactory();
        beans.addBean("webhook", handler);
        return MockMvcBuilders.standaloneSetup(new DiditWebhookController(
                        beans.getBeanProvider(HostedKycWebhookUseCase.class)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private static ObjectNode envelope(String environment, String status) {
        var node = JSON.createObjectNode();
        node.put("timestamp", NOW);
        node.put("created_at", NOW - 5);
        node.put("application_id", "app-test");
        node.put("environment", environment);
        node.put("workflow_id", "wf-test");
        node.put("session_id", "sess-1");
        node.put("webhook_type", "status.updated");
        node.put("status", status);
        return node;
    }

    private static ObjectNode envelope() {
        return envelope("sandbox", "Approved");
    }

    private static byte[] bytes(Object node) throws Exception {
        return JSON.writeValueAsBytes(node);
    }

    private static String hmac(byte[] data, String key) throws Exception {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(data));
    }

    private static String sign(byte[] data) throws Exception {
        return hmac(data, SECRET);
    }

    private static MockHttpServletRequestBuilder request(byte[] body) {
        return post(URL).contentType("application/json").content(body);
    }

    private ResultActions sendSigned(byte[] body) throws Exception {
        return mvc.perform(request(body).header("X-Timestamp", NOW).header("X-Signature", sign(body)));
    }

    private ResultActions sendSigned(ObjectNode node) throws Exception {
        return sendSigned(bytes(node));
    }

    /**
     * Converter MVC chặt (StrictJsonMvcConfig: số/boolean → String bị từ chối) không ảnh hưởng webhook Didit:
     * controller đọc body thô, payload thật có timestamp/created_at dạng số vẫn được nhận.
     */
    @Test
    void converterMvcChatKhongAnhHuongWebhookDidit() throws Exception {
        var handler = new HostedKycWebhook(new HostedKycProperties(true, "sandbox", "app-test", "wf-test",
                SECRET, "https://callback.example.test", DOC_KEY), sessions, JSON,
                Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC));
        var beans = new StaticListableBeanFactory();
        beans.addBean("webhook", handler);
        java.util.List<org.springframework.http.converter.HttpMessageConverter<?>> converters =
                new java.util.ArrayList<>(java.util.List.of(
                        new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter(JSON)));
        new com.influencer.kyc.api.web.StrictJsonMvcConfig().extendMessageConverters(converters);
        mvc = MockMvcBuilders.standaloneSetup(new DiditWebhookController(
                        beans.getBeanProvider(HostedKycWebhookUseCase.class)))
                .setMessageConverters(converters.toArray(new org.springframework.http.converter.HttpMessageConverter<?>[0]))
                .setControllerAdvice(new GlobalExceptionHandler()).build();

        sendSigned(envelope()).andExpect(status().isNoContent());
        verify(sessions).update("sess-1", "sandbox", "APPROVED", Instant.ofEpochSecond(NOW - 5), null);
    }

    // ---------------------------------------------------------------- happy
    @Nested
    class Happy {
        @Test
        void v1SignatureOverRawBodyIsAccepted() throws Exception {
            sendSigned(envelope()).andExpect(status().isNoContent());
            verify(sessions).update("sess-1", "sandbox", "APPROVED", Instant.ofEpochSecond(NOW - 5), null);
        }

        @Test
        void v2SignatureOverCanonicalSortedJsonIsAccepted() throws Exception {
            // Body gửi lên có khoảng trắng + thứ tự key lộn xộn; V2 ký trên JSON đã sort key, compact.
            byte[] raw = ("{ \"status\" : \"Declined\", \"webhook_type\":\"status.updated\", \"timestamp\": " + NOW
                    + ", \"session_id\":\"sess-1\", \"environment\":\"sandbox\", \"created_at\": " + (NOW - 5)
                    + ", \"workflow_id\":\"wf-test\", \"application_id\":\"app-test\" }").getBytes(StandardCharsets.UTF_8);
            var canonical = bytes(new TreeMap<>(JSON.convertValue(JSON.readTree(raw), java.util.Map.class)));
            mvc.perform(request(raw).header("X-Timestamp", NOW).header("X-Signature-V2", sign(canonical)))
                    .andExpect(status().isNoContent());
            verify(sessions).update("sess-1", "sandbox", "DECLINED", Instant.ofEpochSecond(NOW - 5), null);
        }

        @Test
        void uppercaseHexSignatureIsAccepted() throws Exception {
            byte[] body = bytes(envelope());
            mvc.perform(request(body).header("X-Timestamp", NOW).header("X-Signature", sign(body).toUpperCase()))
                    .andExpect(status().isNoContent());
        }

        @Test
        void invalidV2ButValidV1IsAccepted() throws Exception {
            byte[] body = bytes(envelope());
            mvc.perform(request(body).header("X-Timestamp", NOW).header("X-Signature-V2", "0".repeat(64))
                            .header("X-Signature", sign(body)))
                    .andExpect(status().isNoContent());
        }

        @ParameterizedTest(name = "status Didit ''{0}'' → 204")
        @ValueSource(strings = {"Not Started", "In Progress", "Awaiting User", "Approved", "Declined",
                "In Review", "Resubmitted", "Abandoned", "Expired", "Kyc Expired"})
        void everyKnownDiditStatusIsAccepted(String diditStatus) throws Exception {
            sendSigned(envelope("sandbox", diditStatus)).andExpect(status().isNoContent());
        }

        @ParameterizedTest(name = "status ''{0}'' (khác hoa thường/khoảng trắng) → {1}")
        @CsvSource(delimiter = '|', value = {"approved|APPROVED", "APPROVED|APPROVED", "' Declined '|DECLINED",
                "KYC Expired|KYC_EXPIRED", "'kyc   expired'|KYC_EXPIRED", "'In<TAB>Review'|IN_REVIEW",
                "'Kyc<NBSP>Expired'|KYC_EXPIRED"})
        void diditStatusMatchingIgnoresCaseAndWhitespace(String raw, String expected) throws Exception {
            String diditStatus = raw.replace("<TAB>", "\t").replace("<NBSP>", "\u00A0");
            sendSigned(envelope("sandbox", diditStatus)).andExpect(status().isNoContent());
            verify(sessions).update("sess-1", "sandbox", expected, Instant.ofEpochSecond(NOW - 5), null);
        }

        @Test
        void nonStatusEventIsAcknowledgedWithoutUpdate() throws Exception {
            var node = envelope();
            node.put("webhook_type", "data.updated");
            node.remove("status");
            sendSigned(node).andExpect(status().isNoContent());
            verifyNoInteractions(sessions);
        }

        @Test
        void contentTypeIsNotRequired() throws Exception {
            byte[] body = bytes(envelope());
            mvc.perform(post(URL).contentType("text/plain").content(body)
                            .header("X-Timestamp", NOW).header("X-Signature", sign(body)))
                    .andExpect(status().isNoContent());
        }

        @Test
        void timestampAtExactBoundariesIsAccepted() throws Exception {
            for (long ts : new long[]{NOW - 300, NOW + 300}) {
                var node = envelope();
                node.put("timestamp", ts);
                byte[] body = bytes(node);
                mvc.perform(request(body).header("X-Timestamp", ts).header("X-Signature", sign(body)))
                        .andExpect(status().isNoContent());
            }
        }

        @Test
        void liveApprovalWithDocumentStoresHash() throws Exception {
            mvc = build("live");
            var node = envelope("live", "Approved");
            node.set("decision", JSON.readTree("{\"id_verifications\":[{\"document_number\":\"012345678901\"}]}"));
            sendSigned(node).andExpect(status().isNoContent());
            verify(sessions).update(eq("sess-1"), eq("live"), eq("APPROVED"), any(), matches("[0-9a-f]{64}"));
        }
    }

    // ---------------------------------------------------------------- chữ ký
    @Nested
    class Signature {
        @Test
        void missingBothSignaturesIsUnauthorized() throws Exception {
            mvc.perform(request(bytes(envelope())).header("X-Timestamp", NOW))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("KYC_HTTP_401"));
            verifyNoInteractions(sessions);
        }

        @ParameterizedTest(name = "X-Signature ''{0}'' → 401")
        @ValueSource(strings = {"", " ", "abc", "zz", "not-hex-not-hex-not-hex-not-hex-not-hex-not-hex-not-hex-not-hex-",
                "0000000000000000000000000000000000000000000000000000000000000000",
                "00000000000000000000000000000000000000000000000000000000000000000",
                "000000000000000000000000000000000000000000000000000000000000000"})
        void malformedOrWrongSignatureIsUnauthorized(String signature) throws Exception {
            mvc.perform(request(bytes(envelope())).header("X-Timestamp", NOW).header("X-Signature", signature))
                    .andExpect(status().isUnauthorized());
            verifyNoInteractions(sessions);
        }

        @Test
        void signatureWithWrongKeyIsUnauthorized() throws Exception {
            byte[] body = bytes(envelope());
            mvc.perform(request(body).header("X-Timestamp", NOW).header("X-Signature", hmac(body, "other-secret-value-xx")))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void bodyTamperedAfterSigningIsUnauthorized() throws Exception {
            byte[] body = bytes(envelope());
            String signature = sign(body);
            byte[] tampered = bytes(envelope("sandbox", "Declined"));
            mvc.perform(request(tampered).header("X-Timestamp", NOW).header("X-Signature", signature))
                    .andExpect(status().isUnauthorized());
            verifyNoInteractions(sessions);
        }

        @Test
        void v1SignatureOverCanonicalInsteadOfRawIsUnauthorized() throws Exception {
            byte[] raw = ("{\"timestamp\": " + NOW + ",\"created_at\":1,\"application_id\":\"app-test\","
                    + "\"environment\":\"sandbox\",\"workflow_id\":\"wf-test\",\"session_id\":\"s\","
                    + "\"webhook_type\":\"status.updated\",\"status\":\"Approved\"}").getBytes(StandardCharsets.UTF_8);
            var canonical = bytes(new TreeMap<>(JSON.convertValue(JSON.readTree(raw), java.util.Map.class)));
            mvc.perform(request(raw).header("X-Timestamp", NOW).header("X-Signature", sign(canonical)))
                    .andExpect(status().isUnauthorized());
        }
    }

    // ---------------------------------------------------------------- timestamp
    @Nested
    class Timestamp {
        @Test
        void missingTimestampIsUnauthorized() throws Exception {
            byte[] body = bytes(envelope());
            mvc.perform(request(body).header("X-Signature", sign(body))).andExpect(status().isUnauthorized());
        }

        @ParameterizedTest(name = "X-Timestamp ''{0}'' → 401")
        @ValueSource(strings = {"", " ", "abc", "1800000000.5", "2027-01-01T00:00:00Z", "99999999999999999999",
                "-1", "0"})
        void malformedTimestampIsUnauthorized(String timestamp) throws Exception {
            byte[] body = bytes(envelope());
            mvc.perform(request(body).header("X-Timestamp", timestamp).header("X-Signature", sign(body)))
                    .andExpect(status().isUnauthorized());
            verifyNoInteractions(sessions);
        }

        @ParameterizedTest(name = "lệch {0}s → 401")
        @ValueSource(longs = {-301, 301, -86400, 86400})
        void timestampOutsideWindowIsUnauthorized(long skew) throws Exception {
            var node = envelope();
            node.put("timestamp", NOW + skew);
            byte[] body = bytes(node);
            mvc.perform(request(body).header("X-Timestamp", NOW + skew).header("X-Signature", sign(body)))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void headerTimestampDifferentFromPayloadIsUnauthorized() throws Exception {
            byte[] body = bytes(envelope());
            mvc.perform(request(body).header("X-Timestamp", NOW - 1).header("X-Signature", sign(body)))
                    .andExpect(status().isUnauthorized());
        }
    }

    // ---------------------------------------------------------------- body / envelope
    @Nested
    class Body {
        @Test
        void missingBodyIsUnauthorized() throws Exception {
            mvc.perform(post(URL).header("X-Timestamp", NOW).header("X-Signature", sign(new byte[0])))
                    .andExpect(status().isUnauthorized());
            verifyNoInteractions(sessions);
        }

        @ParameterizedTest(name = "body hỏng ''{0}'' → 401")
        @ValueSource(strings = {"{", "{\"timestamp\":", "not json", "[]", "null", "\"string\"", "{}", "123"})
        void malformedOrEmptyJsonEvenIfSignedIsUnauthorized(String raw) throws Exception {
            sendSigned(raw.getBytes(StandardCharsets.UTF_8)).andExpect(status().isUnauthorized());
            verifyNoInteractions(sessions);
        }

        @ParameterizedTest(name = "thiếu field ''{0}'' → 401")
        @ValueSource(strings = {"timestamp", "application_id", "environment", "workflow_id"})
        void missingEnvelopeFieldIsUnauthorized(String field) throws Exception {
            var node = envelope();
            node.remove(field);
            sendSigned(node).andExpect(status().isUnauthorized());
            verifyNoInteractions(sessions);
        }

        @Test
        void missingCreatedAtIsUnauthorized() throws Exception {
            var node = envelope();
            node.remove("created_at");
            sendSigned(node).andExpect(status().isUnauthorized());
            verifyNoInteractions(sessions);
        }

        @ParameterizedTest(name = "created_at ''{0}'' → 401")
        @ValueSource(strings = {"-1", "future", "text"})
        void invalidCreatedAtIsUnauthorized(String kind) throws Exception {
            var node = envelope();
            switch (kind) {
                case "-1" -> node.put("created_at", -1);
                case "future" -> node.put("created_at", NOW + 301);
                default -> node.put("created_at", "yesterday");
            }
            sendSigned(node).andExpect(status().isUnauthorized());
            verifyNoInteractions(sessions);
        }

        @Test
        void timestampAsStringInPayloadIsUnauthorized() throws Exception {
            var node = envelope();
            node.put("timestamp", "abc");
            sendSigned(node).andExpect(status().isUnauthorized());
        }

        @ParameterizedTest(name = "{0} sai → 401")
        @ValueSource(strings = {"application_id", "environment", "workflow_id"})
        void foreignEnvelopeValueIsUnauthorized(String field) throws Exception {
            var node = envelope();
            node.put(field, "other");
            sendSigned(node).andExpect(status().isUnauthorized());
            verifyNoInteractions(sessions);
        }

        @Test
        void liveEventToSandboxServiceIsUnauthorized() throws Exception {
            sendSigned(envelope("live", "Approved")).andExpect(status().isUnauthorized());
        }

        @Test
        void bodyOverTwoMegabytesIsPayloadTooLarge() throws Exception {
            byte[] body = new byte[2_000_001];
            Arrays.fill(body, (byte) ' ');
            mvc.perform(request(body).header("X-Timestamp", NOW).header("X-Signature", sign(body)))
                    .andExpect(status().isPayloadTooLarge());
            verifyNoInteractions(sessions);
        }

        @Test
        void bodyOfExactlyTwoMegabytesIsNotRejectedForSize() throws Exception {
            byte[] json = bytes(envelope());
            byte[] body = new byte[2_000_000];
            Arrays.fill(body, (byte) ' ');
            System.arraycopy(json, 0, body, 0, json.length);
            sendSigned(body).andExpect(status().isNoContent());
        }

        @Test
        void sessionNotAttachedYetIsServiceUnavailableForRetry() throws Exception {
            when(sessions.update(anyString(), anyString(), anyString(), any(), any())).thenReturn(false);
            sendSigned(envelope()).andExpect(status().isServiceUnavailable());
        }

        @Test
        void liveApprovalWithoutDocumentNumberIsServiceUnavailable() throws Exception {
            mvc = build("live");
            sendSigned(envelope("live", "Approved")).andExpect(status().isServiceUnavailable());
            verifyNoInteractions(sessions);
        }

        @ParameterizedTest(name = "status lạ ''{0}'' → 503")
        @ValueSource(strings = {"Unknown", "Pending Review", "Approvedd", "Kyc_Expired", "InReview"})
        void unknownDiditStatusIsServiceUnavailableForRetryAndChangesNothing(String diditStatus) throws Exception {
            sendSigned(envelope("sandbox", diditStatus)).andExpect(status().isServiceUnavailable());
            verifyNoInteractions(sessions);
        }

        @Test
        void liveApprovalInDifferentCaseStillRequiresDocumentHash() throws Exception {
            mvc = build("live");
            sendSigned(envelope("live", "approved")).andExpect(status().isServiceUnavailable());
            verifyNoInteractions(sessions);
            var node = envelope("live", " APPROVED ");
            node.set("decision", JSON.readTree("{\"id_verifications\":[{\"document_number\":\"012345678901\"}]}"));
            sendSigned(node).andExpect(status().isNoContent());
            verify(sessions).update(eq("sess-1"), eq("live"), eq("APPROVED"), any(), matches("[0-9a-f]{64}"));
        }

        @Test
        void unknownStatusIsCheckedBeforeEventTime() throws Exception {
            var node = envelope("sandbox", "Brand New Status");
            node.put("created_at", NOW + 10_000);
            sendSigned(node).andExpect(status().isServiceUnavailable());
            verifyNoInteractions(sessions);
        }

        @Test
        @ExtendWith(OutputCaptureExtension.class)
        void unknownStatusIsNotEchoedInLogOrResponse(CapturedOutput output) throws Exception {
            String secretLooking = "Nguyen Van A 012345678901";
            var result = sendSigned(envelope("sandbox", secretLooking))
                    .andExpect(status().isServiceUnavailable()).andReturn();
            assertThat(result.getResponse().getContentAsString()).doesNotContain(secretLooking);
            assertThat(output.getAll()).contains("reason=unknown_status").doesNotContain(secretLooking)
                    .doesNotContain("012345678901");
        }

        @ParameterizedTest(name = "status rỗng ''{0}'' → 400")
        @ValueSource(strings = {"", "   ", "\t\n", "\u00A0", "\u2003"})
        void blankStatusIsBadRequest(String diditStatus) throws Exception {
            sendSigned(envelope("sandbox", diditStatus)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("KYC_HTTP_400"));
            verifyNoInteractions(sessions);
        }

        @Test
        void missingOrNonTextStatusIsBadRequestAndChangesNothing() throws Exception {
            var missing = envelope();
            missing.remove("status");
            sendSigned(missing).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("KYC_HTTP_400"));
            var nullStatus = envelope();
            nullStatus.putNull("status");
            sendSigned(nullStatus).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("KYC_HTTP_400"));
            var objectStatus = envelope();
            objectStatus.putObject("status").put("value", "Approved");
            sendSigned(objectStatus).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("KYC_HTTP_400"));
            var arrayStatus = envelope();
            arrayStatus.putArray("status").add("Approved");
            sendSigned(arrayStatus).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("KYC_HTTP_400"));
            var numberStatus = envelope();
            numberStatus.put("status", 1);
            sendSigned(numberStatus).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("KYC_HTTP_400"));
            var booleanStatus = envelope();
            booleanStatus.put("status", true);
            sendSigned(booleanStatus).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("KYC_HTTP_400"));
            verifyNoInteractions(sessions);
        }
    }
}
