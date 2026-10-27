package com.influencer.kyc.core.application.port.out;

import java.util.Optional;
import java.util.UUID;

/**
 * Outbound lấy HMAC số thuế khai báo từ koc-service (internal API) —
 * CHỈ nhận hash, KHÔNG BAO GIỜ nhận plaintext số CCCD.
 *
 * <p>Adapter: {@code infra/koc/KocTaxIdHashAdapter} (gọi
 * {@code GET /api/v1/internal/koc-profiles/{id}/tax-id-hash}).</p>
 */
public interface TaxIdHashPort {

    /**
     * @return hash HMAC của tax id đã khai báo; empty = chưa khai thuế
     * @throws RuntimeException koc-service không phản hồi / lỗi server —
     *                          service tự bắt và fail-open (audit ERROR, không chặn KYC)
     */
    Optional<String> getTaxIdHash(UUID kocId);
}
