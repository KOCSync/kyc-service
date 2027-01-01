package com.influencer.kyc.web;

import com.influencer.kyc.api.security.SecurityConfig;
import com.influencer.kyc.api.security.WebSecurityProperties;
import com.influencer.kyc.api.web.InternalKycController;
import com.influencer.kyc.api.web.error.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Internal route đi qua filter chain thật: không cần JWT (permitAll), chỉ X-Internal-Secret quyết định.
 * Bearer token rác không được làm đổi kết quả thành 401 cho internal; route khác vẫn 401.
 */
@SpringJUnitWebConfig(InternalKycSecurityTest.Config.class)
@TestPropertySource(properties = "app.internal.secret=" + InternalKycSecurityTest.SECRET)
class InternalKycSecurityTest {
    static final String SECRET = "fake-internal-secret-security";
    private static final String KOC = "11111111-2222-3333-4444-555555555555";

    @Autowired private WebApplicationContext context;
    private MockMvc mvc;

    @BeforeEach
    void setUp() { mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build(); }

    @Test
    void internalWithoutJwtAndWithoutSecretIsForbiddenNotUnauthorized() throws Exception {
        mvc.perform(get("/api/v1/internal/records/" + KOC))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("KOC_002"));
        mvc.perform(post("/api/v1/internal/sessions/" + KOC)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/internal/verifications")).andExpect(status().isForbidden());
    }

    @Test
    void internalWithSecretAndNoJwtIsAllowed() throws Exception {
        mvc.perform(get("/api/v1/internal/records/" + KOC).header("X-Internal-Secret", SECRET))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NOT_STARTED"));
    }

    @Test
    void internalUnderDeployedContextPathIsPublic() throws Exception {
        mvc.perform(get("/kyc/api/v1/internal/records/" + KOC).contextPath("/kyc").header("X-Internal-Secret", SECRET))
                .andExpect(status().isOk());
    }

    @Test
    void nonInternalRouteWithoutJwtIsUnauthorized() throws Exception {
        mvc.perform(get("/api/v1/kyc/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/internalx/records/" + KOC).header("X-Internal-Secret", SECRET))
                .andExpect(status().isUnauthorized());
    }

    @TestConfiguration
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, InternalKycController.class, GlobalExceptionHandler.class})
    static class Config {
        @Bean WebSecurityProperties securityProperties() {
            return new WebSecurityProperties("http://127.0.0.1:1/unused-jwks", "https://example.com");
        }
    }
}
