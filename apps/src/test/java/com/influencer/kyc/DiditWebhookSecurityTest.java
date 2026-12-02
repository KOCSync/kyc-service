package com.influencer.kyc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencer.kyc.api.security.SecurityConfig;
import com.influencer.kyc.api.security.WebSecurityProperties;
import com.influencer.kyc.api.web.DiditWebhookController;
import com.influencer.kyc.api.web.error.GlobalExceptionHandler;
import com.influencer.kyc.core.application.port.in.HostedKycWebhookUseCase;
import com.influencer.kyc.core.application.port.out.HostedKycPort;
import com.influencer.kyc.infra.didit.HostedKycProperties;
import com.influencer.kyc.infra.didit.HostedKycWebhook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitWebConfig(DiditWebhookSecurityTest.Config.class)
class DiditWebhookSecurityTest {
    private static final String SECRET = "synthetic-secret-security-test";
    private static final long NOW = 1800000000L;
    @Autowired private WebApplicationContext context;
    private MockMvc mvc;

    @BeforeEach
    void setUp() { mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build(); }

    @Test
    void signedWebhookUnderDeployedContextPathDoesNotRequireIdentityJwt() throws Exception {
        byte[] body = payload();
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mvc.perform(post("/kyc/api/v1/kyc/webhooks/didit").contextPath("/kyc")
                        .contentType("application/json").content(body)
                        .header("X-Timestamp", NOW).header("X-Signature", HexFormat.of().formatHex(mac.doFinal(body))))
                .andExpect(status().isNoContent());
    }

    @Test
    void publicWebhookStillRejectsInvalidHmac() throws Exception {
        mvc.perform(post("/kyc/api/v1/kyc/webhooks/didit").contextPath("/kyc")
                        .contentType("application/json").content(payload())
                        .header("X-Timestamp", NOW).header("X-Signature", "0".repeat(64)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void otherRoutesStillRequireIdentityJwt() throws Exception {
        mvc.perform(post("/kyc/api/v1/private").contextPath("/kyc"))
                .andExpect(status().isUnauthorized());
    }

    private byte[] payload() {
        return ("""
                {"timestamp":%d,"created_at":%d,"application_id":"test-app","environment":"sandbox",
                 "workflow_id":"test-workflow","session_id":"synthetic","webhook_type":"status.updated","status":"Approved"}
                """.formatted(NOW, NOW)).getBytes(StandardCharsets.UTF_8);
    }

    @TestConfiguration
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, DiditWebhookController.class, GlobalExceptionHandler.class})
    static class Config {
        @Bean WebSecurityProperties securityProperties() {
            return new WebSecurityProperties("http://127.0.0.1:1/unused-jwks", "https://example.com");
        }
        @Bean HostedKycWebhookUseCase webhook() {
            var sessions = mock(HostedKycPort.class);
            when(sessions.update(anyString(), anyString(), anyString(), any(), any())).thenReturn(true);
            return new HostedKycWebhook(new HostedKycProperties(true, "sandbox", "test-app", "test-workflow",
                    SECRET, "https://example.com"), sessions, new ObjectMapper(),
                    Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC));
        }
    }
}
