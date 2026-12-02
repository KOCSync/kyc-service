package com.influencer.kyc;

import com.influencer.kyc.infra.didit.HostedKycProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.TestConfiguration;
import static org.assertj.core.api.Assertions.*;

class HostedKycPropertiesBindingTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Config.class)
            .withPropertyValues(
                    "app.didit.hosted.enabled=true",
                    "app.didit.hosted.environment=sandbox",
                    "app.didit.hosted.application-id=synthetic-app",
                    "app.didit.hosted.workflow-id=synthetic-workflow",
                    "app.didit.hosted.webhook-secret=synthetic-binding-test-secret",
                    "app.didit.hosted.callback-url=https://example.com/kyc/complete");

    @Test
    void springBindsSandboxPropertiesWithoutADefaultConstructor() {
        runner.run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(HostedKycProperties.class);
            var settings = context.getBean(HostedKycProperties.class);
            assertThat(settings.enabled()).isTrue();
            assertThat(settings.environment()).isEqualTo("sandbox");
            assertThat(settings.applicationId()).isEqualTo("synthetic-app");
            assertThat(settings.workflowId()).isEqualTo("synthetic-workflow");
            assertThat(settings.webhookSecret()).isEqualTo("synthetic-binding-test-secret");
        });
    }

    @Test
    void liveModeStillRequiresDocumentHmacKey() {
        runner.withPropertyValues("app.didit.hosted.environment=live").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .hasRootCauseMessage("Live KYC requires KYC_DOCUMENT_HMAC_KEY for document matching");
        });
    }

    @Test
    void liveModeBindsAllCanonicalConstructorFields() {
        runner.withPropertyValues("app.didit.hosted.environment=live",
                "app.didit.hosted.document-hmac-key=synthetic-document-key").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(HostedKycProperties.class).documentHmacKey())
                    .isEqualTo("synthetic-document-key");
        });
    }

    @Test
    void disabledConfigurationCanBeBoundWithoutSecrets() {
        new ApplicationContextRunner().withUserConfiguration(Config.class)
                .withPropertyValues("app.didit.hosted.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(HostedKycProperties.class).enabled()).isFalse();
                });
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(HostedKycProperties.class)
    static class Config {}
}
