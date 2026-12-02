package com.influencer.kyc.core.application.port.in;

public interface HostedKycWebhookUseCase {
    void accept(byte[] raw, String signature, String timestamp);
    default void acceptSigned(byte[] raw, String signature, String signatureV2, String timestamp) {
        accept(raw, signature, timestamp);
    }
}
