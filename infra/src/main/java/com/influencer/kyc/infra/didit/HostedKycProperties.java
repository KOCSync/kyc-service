package com.influencer.kyc.infra.didit;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

@ConfigurationProperties("app.didit.hosted")
public record HostedKycProperties(boolean enabled, String environment, String applicationId,
                                  String workflowId, String webhookSecret, String callbackUrl,
                                  String documentHmacKey) {
    public HostedKycProperties(boolean enabled, String environment, String applicationId,
                               String workflowId, String webhookSecret, String callbackUrl) {
        this(enabled, environment, applicationId, workflowId, webhookSecret, callbackUrl, "");
    }
    @ConstructorBinding
    public HostedKycProperties {
        if (enabled && (!"sandbox".equals(environment) && !"live".equals(environment))) {
            throw new IllegalStateException("Configure DIDIT_ENVIRONMENT as sandbox or live");
        }
        if (enabled && (applicationId == null || applicationId.isBlank()
                || workflowId == null || workflowId.isBlank()
                || webhookSecret == null || webhookSecret.length() < 16
                || callbackUrl == null || !callbackUrl.startsWith("https://"))) {
            throw new IllegalStateException("Hosted KYC requires application, workflow, webhook secret and HTTPS callback configuration");
        }
        if (enabled && "live".equals(environment) && (documentHmacKey == null || documentHmacKey.isBlank())) {
            throw new IllegalStateException("Live KYC requires KYC_DOCUMENT_HMAC_KEY for document matching");
        }
    }

    @Override
    public String toString() {
        return "HostedKycProperties[enabled=" + enabled + ", environment=" + environment + "]";
    }
}
