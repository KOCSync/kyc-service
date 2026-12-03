package com.influencer.kyc;

import com.influencer.kyc.config.UseCaseConfig;
import com.influencer.kyc.api.web.InternalKycController;
import com.influencer.kyc.core.application.port.out.HostedKycPort;
import com.influencer.kyc.core.application.port.out.HostedKycProviderPort;
import com.influencer.kyc.core.application.service.HostedKycService;
import com.influencer.kyc.infra.didit.HostedKycProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class HostedKycDemoApprovalWiringTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(UseCaseConfig.class)
            .withPropertyValues("app.didit.hosted.enabled=true")
            .withBean(HostedKycPort.class, () -> mock(HostedKycPort.class))
            .withBean(HostedKycProviderPort.class, () -> mock(HostedKycProviderPort.class))
            .withBean(HostedKycProperties.class, () -> new HostedKycProperties(true, "sandbox",
                    "fixture-app", "fixture-workflow", "synthetic-webhook-secret", "https://example.com"));

    private final HostedKycPort.Session approved = new HostedKycPort.Session(
            null, null, "sandbox", "fixture-session", null, "APPROVED", null);

    @Test
    void disabledHostedServiceStillReturnsNotStarted() {
        var beans = new StaticListableBeanFactory();
        var controller = new InternalKycController("fixture-internal", beans.getBeanProvider(HostedKycService.class));
        assertThat(controller.record(java.util.UUID.randomUUID(), "fixture-internal").status())
                .isEqualTo("NOT_STARTED");
    }

    @Test
    void defaultConfigurationKeepsSandboxIsolated() {
        context.run(result -> assertThat(result.getBean(HostedKycService.class).effectiveStatus(approved))
                .isEqualTo("SANDBOX_APPROVED"));
    }

    @Test
    void explicitDemoPropertyEnablesApprovedStatus() {
        context.withPropertyValues("app.didit.hosted.allow-sandbox-approval=true")
                .run(result -> assertThat(result.getBean(HostedKycService.class).effectiveStatus(approved))
                        .isEqualTo("APPROVED"));
    }
}
