package com.influencer.kyc;

import com.influencer.kyc.api.web.DiditWebhookController;
import com.influencer.kyc.api.web.error.GlobalExceptionHandler;
import com.influencer.kyc.core.application.port.in.HostedKycWebhookUseCase;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class DiditWebhookHttpTest {
    @Test
    void badSignatureReturnsUnauthorizedThroughGlobalAdvice() throws Exception {
        var handler = mock(HostedKycWebhookUseCase.class);
        doThrow(new SecurityException()).when(handler).acceptSigned(any(), any(), any(), any());
        var beans = new org.springframework.beans.factory.support.StaticListableBeanFactory();
        beans.addBean("webhook", handler);
        var mvc = MockMvcBuilders.standaloneSetup(new DiditWebhookController(
                beans.getBeanProvider(HostedKycWebhookUseCase.class)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(post("/api/v1/kyc/webhooks/didit").contentType("application/json").content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void disabledWebhookReturnsServiceUnavailable() throws Exception {
        var beans = new org.springframework.beans.factory.support.StaticListableBeanFactory();
        var mvc = MockMvcBuilders.standaloneSetup(new DiditWebhookController(
                beans.getBeanProvider(HostedKycWebhookUseCase.class)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(post("/api/v1/kyc/webhooks/didit").contentType("application/json").content("{}"))
                .andExpect(status().isServiceUnavailable());
    }
}
