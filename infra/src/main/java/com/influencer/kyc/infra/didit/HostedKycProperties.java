package com.influencer.kyc.infra.didit;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import java.util.ArrayList;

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
        if (enabled) {
            var invalid = new ArrayList<String>();
            if (applicationId == null || applicationId.isBlank()) invalid.add("DIDIT_APPLICATION_ID");
            if (workflowId == null || workflowId.isBlank()) invalid.add("DIDIT_WORKFLOW_ID");
            if (webhookSecret == null || webhookSecret.length() < 16) invalid.add("DIDIT_WEBHOOK_SECRET (minimum 16 characters)");
            if (callbackUrl == null || !callbackUrl.startsWith("https://")) invalid.add("DIDIT_CALLBACK_URL (HTTPS required)");
            if (!invalid.isEmpty()) {
                // Report names only. Never include bound configuration values in startup errors.
                throw new IllegalStateException("Hosted KYC invalid configuration: " + String.join(", ", invalid));
            }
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
