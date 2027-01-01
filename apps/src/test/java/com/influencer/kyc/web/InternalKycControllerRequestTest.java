package com.influencer.kyc.web;

import com.influencer.kyc.api.web.InternalKycController;
import com.influencer.kyc.api.web.error.GlobalExceptionHandler;
import com.influencer.kyc.core.application.port.out.HostedKycPort;
import com.influencer.kyc.core.application.port.out.HostedKycProviderPort;
import com.influencer.kyc.core.application.service.HostedKycService;
import com.influencer.kyc.core.domain.exception.HostedKycUnavailableException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Kiểm tra dữ liệu request đầu vào cho internal API (facade koc-service gọi):
 * X-Internal-Secret, UUID ở path, body/multipart, mapping lỗi use case → status.
 * Dùng HostedKycService thật với port giả (mock) — không gọi Didit.
 */
class InternalKycControllerRequestTest {

    private static final String SECRET = "fake-internal-secret-for-tests";
    private static final String BASE = "/api/v1/internal";
    private static final Instant NOW = Instant.parse("2027-01-01T00:00:00Z");
    private static final UUID KOC = UUID.fromString("11111111-2222-3333-4444-555555555555");

    private HostedKycPort sessions;
    private HostedKycProviderPort provider;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        sessions = mock(HostedKycPort.class);
        provider = mock(HostedKycProviderPort.class);
        mvc = build(new HostedKycService(sessions, provider, "sandbox", Clock.fixed(NOW, ZoneOffset.UTC)));
    }

    private static MockMvc build(HostedKycService service) {
        var beans = new StaticListableBeanFactory();
        if (service != null) beans.addBean("hosted", service);
        return MockMvcBuilders.standaloneSetup(new InternalKycController(SECRET,
                        beans.getBeanProvider(HostedKycService.class)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private static MockHttpServletRequestBuilder withSecret(MockHttpServletRequestBuilder request) {
        return request.header("X-Internal-Secret", SECRET);
    }

    private HostedKycPort.Session session(String status, String sessionId, Instant expiresAt, String hash) {
        return new HostedKycPort.Session(KOC, UUID.randomUUID(), "sandbox", sessionId,
                sessionId == null ? null : "https://verify.example.test/" + sessionId, status, expiresAt, hash);
    }

    // ---------------------------------------------------------------- khởi tạo
    @Test
    void constructorRejectsMissingSecret() {
        var beans = new StaticListableBeanFactory();
        assertThatThrownBy(() -> new InternalKycController(null, beans.getBeanProvider(HostedKycService.class)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new InternalKycController("", beans.getBeanProvider(HostedKycService.class)))
                .isInstanceOf(IllegalStateException.class);
    }

    // ---------------------------------------------------------------- X-Internal-Secret
    @Nested
    class InternalSecret {

        @ParameterizedTest(name = "secret sai ''{0}'' → 403")
        @ValueSource(strings = {"wrong", " ", "FAKE-INTERNAL-SECRET-FOR-TESTS", "fake-internal-secret-for-tests ",
                " fake-internal-secret-for-tests", "fake-internal-secret-for-test", "fake-internal-secret-for-testsX"})
        void wrongSecretIsForbiddenOnEveryEndpoint(String secret) throws Exception {
            mvc.perform(post(BASE + "/verifications").header("X-Internal-Secret", secret))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("KOC_002"));
            mvc.perform(post(BASE + "/sessions/" + KOC).header("X-Internal-Secret", secret))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("KOC_002"));
            mvc.perform(get(BASE + "/records/" + KOC).header("X-Internal-Secret", secret))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("KOC_002"));
            verifyNoInteractions(sessions, provider);
        }

        @Test
        void missingSecretHeaderIsForbidden() throws Exception {
            mvc.perform(post(BASE + "/verifications")).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.message").value("Invalid internal secret"));
            mvc.perform(post(BASE + "/sessions/" + KOC)).andExpect(status().isForbidden());
            mvc.perform(get(BASE + "/records/" + KOC)).andExpect(status().isForbidden());
            verifyNoInteractions(sessions, provider);
        }

        @Test
        void emptySecretHeaderIsForbidden() throws Exception {
            mvc.perform(get(BASE + "/records/" + KOC).header("X-Internal-Secret", ""))
                    .andExpect(status().isForbidden());
        }

        @Test
        void secretInQueryInsteadOfHeaderIsForbidden() throws Exception {
            mvc.perform(get(BASE + "/records/" + KOC).param("X-Internal-Secret", SECRET))
                    .andExpect(status().isForbidden());
        }

        @Test
        void errorBodyFollowsContract() throws Exception {
            mvc.perform(get(BASE + "/records/" + KOC))
                    .andExpect(jsonPath("$.timestamp").exists())
                    .andExpect(jsonPath("$.status").value(403))
                    .andExpect(jsonPath("$.error").value("Forbidden"))
                    .andExpect(jsonPath("$.errors").doesNotExist());
        }
    }

    // ---------------------------------------------------------------- POST /verifications (multipart, đã ngừng)
    @Nested
    class Verifications {
        private static final String MSG = "Vui lòng dùng phiên xác minh danh tính Didit.";
        private final MockMultipartFile front = new MockMultipartFile("front", "front.jpg", "image/jpeg", new byte[]{1, 2, 3});
        private final MockMultipartFile selfie = new MockMultipartFile("selfie", "selfie.jpg", "image/jpeg", new byte[]{4, 5, 6});

        @Test
        void validMultipartIsRejectedBecauseFlowMovedToDidit() throws Exception {
            mvc.perform(withSecret(multipart(BASE + "/verifications").file(front).file(selfie)
                            .param("kocId", KOC.toString())))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("KOC_002"))
                    .andExpect(jsonPath("$.message").value(MSG));
            verifyNoInteractions(sessions, provider);
        }

        @Test
        void missingImagesStillReturnsDeprecationNotServerError() throws Exception {
            mvc.perform(withSecret(multipart(BASE + "/verifications").file(front)))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value(MSG));
            mvc.perform(withSecret(multipart(BASE + "/verifications")))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value(MSG));
        }

        @Test
        void wrongFileTypeStillReturnsDeprecation() throws Exception {
            var pdf = new MockMultipartFile("front", "front.pdf", "application/pdf", "%PDF-1.4".getBytes());
            var exe = new MockMultipartFile("selfie", "selfie.exe", "application/octet-stream", new byte[]{0x4d, 0x5a});
            mvc.perform(withSecret(multipart(BASE + "/verifications").file(pdf).file(exe)))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value(MSG));
        }

        @Test
        void oversizedFileStillReturnsDeprecation() throws Exception {
            // Giới hạn 12MB thật do container (spring.servlet.multipart) áp, không có trong MockMvc.
            var big = new MockMultipartFile("front", "big.jpg", "image/jpeg", new byte[13 * 1024 * 1024]);
            mvc.perform(withSecret(multipart(BASE + "/verifications").file(big).file(selfie)))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value(MSG));
        }

        @Test
        void emptyFileStillReturnsDeprecation() throws Exception {
            var empty = new MockMultipartFile("front", "front.jpg", "image/jpeg", new byte[0]);
            mvc.perform(withSecret(multipart(BASE + "/verifications").file(empty).file(selfie)))
                    .andExpect(status().isForbidden());
        }

        @Test
        void jsonOrNoBodyStillReturnsDeprecation() throws Exception {
            mvc.perform(withSecret(post(BASE + "/verifications")))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value(MSG));
            mvc.perform(withSecret(post(BASE + "/verifications").contentType(MediaType.APPLICATION_JSON).content("{bad json")))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value(MSG));
        }

        @Test
        void wrongSecretWithMultipartIsGenericForbidden() throws Exception {
            mvc.perform(multipart(BASE + "/verifications").file(front).file(selfie).header("X-Internal-Secret", "nope"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.message").value("Invalid internal secret"));
        }
    }

    // ---------------------------------------------------------------- POST /sessions/{kocId}
    @Nested
    class StartSession {

        @Test
        void happyCreatesSessionAndReturnsShape() throws Exception {
            var created = session("NOT_STARTED", "sess-1", NOW.plusSeconds(3600), null);
            when(sessions.find(KOC, "sandbox")).thenReturn(Optional.empty(), Optional.of(created));
            when(sessions.reserve(eq(KOC), any(), eq("sandbox"), eq(NOW))).thenReturn(true);
            when(provider.create(any())).thenReturn(new HostedKycProviderPort.Created(
                    "sess-1", created.url(), created.expiresAt()));

            mvc.perform(withSecret(post(BASE + "/sessions/" + KOC)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.kocId").value(KOC.toString()))
                    .andExpect(jsonPath("$.sessionId").value("sess-1"))
                    .andExpect(jsonPath("$.url").value(created.url()))
                    .andExpect(jsonPath("$.status").value("NOT_STARTED"));
            verify(provider).create(any());
        }

        @Test
        void existingActiveSessionIsReturnedWithoutCallingProvider() throws Exception {
            when(sessions.find(KOC, "sandbox"))
                    .thenReturn(Optional.of(session("IN_PROGRESS", "sess-2", NOW.plusSeconds(60), null)));
            mvc.perform(withSecret(post(BASE + "/sessions/" + KOC)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.sessionId").value("sess-2"));
            verifyNoInteractions(provider);
        }

        @Test
        void uppercaseUuidIsAccepted() throws Exception {
            when(sessions.find(KOC, "sandbox"))
                    .thenReturn(Optional.of(session("APPROVED", "sess-3", null, null)));
            mvc.perform(withSecret(post(BASE + "/sessions/" + KOC.toString().toUpperCase())))
                    .andExpect(status().isOk());
        }

        @Test
        void requestBodyIsIgnored() throws Exception {
            when(sessions.find(KOC, "sandbox"))
                    .thenReturn(Optional.of(session("APPROVED", "sess-3", null, null)));
            mvc.perform(withSecret(post(BASE + "/sessions/" + KOC))
                            .contentType(MediaType.APPLICATION_JSON).content("{\"kocId\":\"not-a-uuid\"}"))
                    .andExpect(status().isOk());
        }

        @ParameterizedTest(name = "kocId sai ''{0}'' → 400")
        @ValueSource(strings = {"abc", "123", "null", "11111111-2222-3333-4444-55555555555Z",
                "11111111222233334444555555555555", "11111111-2222-3333-4444-555555555555-6",
                "' OR 1=1 --", "%20"})
        void malformedUuidIsBadRequest(String kocId) throws Exception {
            mvc.perform(withSecret(post(BASE + "/sessions/" + kocId)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("REQ_002"));
            verifyNoInteractions(sessions, provider);
        }

        @Test
        void malformedUuidWithoutSecretIsStillBadRequest() throws Exception {
            // Spring convert path trước khi controller check secret → 400 (không lộ dữ liệu).
            mvc.perform(post(BASE + "/sessions/abc")).andExpect(status().isBadRequest());
        }

        @Disabled("BUG: thiếu kocId ở path (POST /sessions/) → NoResourceFoundException rơi vào handleAny(Throwable)"
                + " → 500; mong đợi 404")
        @Test
        void missingKocIdPathIsNotFound() throws Exception {
            mvc.perform(withSecret(post(BASE + "/sessions/"))).andExpect(status().isNotFound());
        }

        @Test
        void hostedKycDisabledIsServiceUnavailable() throws Exception {
            mvc = build(null);
            mvc.perform(withSecret(post(BASE + "/sessions/" + KOC)))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("KYC_HTTP_503"));
        }

        @Test
        void providerUnavailableIsBadGateway() throws Exception {
            when(sessions.find(KOC, "sandbox")).thenReturn(Optional.empty());
            when(sessions.reserve(eq(KOC), any(), eq("sandbox"), eq(NOW))).thenReturn(true);
            when(provider.create(any())).thenThrow(new HostedKycUnavailableException());
            mvc.perform(withSecret(post(BASE + "/sessions/" + KOC)))
                    .andExpect(status().isBadGateway())
                    .andExpect(jsonPath("$.code").value("KYC_HTTP_502"));
        }

        @Disabled("BUG: phiên hết hạn nhưng renew thất bại → HostedKycService.requireReady ném IllegalStateException"
                + " → GlobalExceptionHandler.handleAny trả 500 SYS_001 'Internal server error' (mất message);"
                + " mong đợi 409 kèm message 'Phiên KYC đã hết hạn...'")
        @Test
        void expiredSessionThatCannotRenewIsConflict() throws Exception {
            var expired = session("EXPIRED", "sess-old", NOW.minusSeconds(60), null);
            when(sessions.find(KOC, "sandbox")).thenReturn(Optional.of(expired));
            when(sessions.renew(eq(KOC), any(), any(), eq("sandbox"), eq(NOW))).thenReturn(false);
            mvc.perform(withSecret(post(BASE + "/sessions/" + KOC)))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.message").value("Phiên KYC đã hết hạn. Vui lòng liên hệ hỗ trợ."));
        }

        @Test
        void expiredSessionThatCannotRenewCurrentlyReturns500() throws Exception {
            // Ghi nhận hành vi hiện tại của BUG phía trên (để thấy khi ai đó sửa).
            var expired = session("EXPIRED", "sess-old", NOW.minusSeconds(60), null);
            when(sessions.find(KOC, "sandbox")).thenReturn(Optional.of(expired));
            when(sessions.renew(eq(KOC), any(), any(), eq("sandbox"), eq(NOW))).thenReturn(false);
            mvc.perform(withSecret(post(BASE + "/sessions/" + KOC)))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.code").value("SYS_001"));
        }

        @Disabled("BUG: method không hỗ trợ (GET /sessions/{id}) rơi vào handleAny(Throwable) → 500; mong đợi 405")
        @Test
        void wrongMethodIsMethodNotAllowed() throws Exception {
            mvc.perform(withSecret(get(BASE + "/sessions/" + KOC))).andExpect(status().isMethodNotAllowed());
        }
    }

    // ---------------------------------------------------------------- GET /records/{kocId}
    @Nested
    class Records {

        @Test
        void noSessionReturnsNotStarted() throws Exception {
            when(sessions.find(KOC, "sandbox")).thenReturn(Optional.empty());
            mvc.perform(withSecret(get(BASE + "/records/" + KOC)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.kocId").value(KOC.toString()))
                    .andExpect(jsonPath("$.status").value("NOT_STARTED"))
                    .andExpect(jsonPath("$.decisionSummary").value(nullValue()))
                    .andExpect(jsonPath("$.documentHash").value(nullValue()));
        }

        @Test
        void sandboxApprovedIsPrefixed() throws Exception {
            when(sessions.find(KOC, "sandbox"))
                    .thenReturn(Optional.of(session("APPROVED", "sess", null, "hash-abc")));
            mvc.perform(withSecret(get(BASE + "/records/" + KOC)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("SANDBOX_APPROVED"))
                    .andExpect(jsonPath("$.documentHash").value("hash-abc"));
        }

        @Test
        void liveStatusIsReturnedAsIs() throws Exception {
            mvc = build(new HostedKycService(sessions, provider, "live", Clock.fixed(NOW, ZoneOffset.UTC)));
            when(sessions.find(KOC, "live")).thenReturn(Optional.of(new HostedKycPort.Session(
                    KOC, UUID.randomUUID(), "live", "sess", null, "DECLINED", null, null)));
            mvc.perform(withSecret(get(BASE + "/records/" + KOC)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DECLINED"));
        }

        @Test
        void hostedKycDisabledReturnsNotStarted() throws Exception {
            mvc = build(null);
            mvc.perform(withSecret(get(BASE + "/records/" + KOC)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NOT_STARTED"));
        }

        @Test
        void queryParamsAreIgnored() throws Exception {
            when(sessions.find(KOC, "sandbox")).thenReturn(Optional.empty());
            mvc.perform(withSecret(get(BASE + "/records/" + KOC).param("page", "-1").param("size", "99999999999")))
                    .andExpect(status().isOk());
        }

        @ParameterizedTest(name = "kocId sai ''{0}'' → 400")
        @ValueSource(strings = {"abc", "0", "-1", "null", "11111111-2222-3333-4444",
                "zzzzzzzz-zzzz-zzzz-zzzz-zzzzzzzzzzzz"})
        void malformedUuidIsBadRequest(String kocId) throws Exception {
            mvc.perform(withSecret(get(BASE + "/records/" + kocId)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("REQ_002"));
            verifyNoInteractions(sessions);
        }

        @Disabled("BUG: thiếu kocId ở path (GET /records/) → NoResourceFoundException rơi vào handleAny(Throwable)"
                + " → 500; mong đợi 404")
        @Test
        void missingKocIdPathIsNotFound() throws Exception {
            mvc.perform(withSecret(get(BASE + "/records/"))).andExpect(status().isNotFound());
        }

        @Test
        void unmatchedPathCurrentlyReturns500() throws Exception {
            // Ghi nhận hành vi hiện tại của BUG phía trên.
            mvc.perform(withSecret(get(BASE + "/records/"))).andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.code").value("SYS_001"));
        }

        @Disabled("BUG: method không hỗ trợ (POST /records/{id}) rơi vào handleAny(Throwable) → 500; mong đợi 405")
        @Test
        void wrongMethodIsMethodNotAllowed() throws Exception {
            mvc.perform(withSecret(post(BASE + "/records/" + KOC))).andExpect(status().isMethodNotAllowed());
        }
    }
}
