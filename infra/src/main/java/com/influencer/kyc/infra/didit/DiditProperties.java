package com.influencer.kyc.infra.didit;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Cau hinh Didit KYC: {@code app.didit.*} â€” pattern F2 (mirror IdentityLinkProperties).
 *
 * <p>Standalone APIs (ID Verification + Face Match) â€” khong can workflow/webhook.
 * Guard: thieu/rong API key < 16 ky tu -> service tu choi khoi dong (fail-fast).
 * Key chi lay tu env, khong log, khong xuat response.</p>
 *
 * @param baseUrl   Base URL Didit verification API
 * @param apiKey    API key application (sandbox hoac live) â€” bat buoc, toi thieu 16 ky tu
 */
@ConfigurationProperties(prefix = "app.didit")
@Validated
public record DiditProperties(
        @NotBlank String baseUrl,
        @NotBlank @Size(min = 16, max = 256) String apiKey) {

    /** Guard chay ngay khi bind â€” khong phu thuoc validator ca dang hoat dong. */
    public DiditProperties {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalStateException("app.didit.base-url chua duoc cau hinh");
        }
        if (apiKey == null || apiKey.length() < 16) {
            throw new IllegalStateException(
                    "DIDIT_API_KEY chua duoc cau hinh (bat buoc, toi thieu 16 ky tu)");
        }
    }
}
