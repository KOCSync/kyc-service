package com.influencer.kyc.core.domain.exception;

/**
 * Phiên KYC đã hết hạn nhưng không gia hạn được (đang có caller khác gia hạn,
 * hoặc bản ghi đã đổi) — api layer map → 409 KYC_001, giữ nguyên message cho KOC.
 */
public class KycSessionExpiredException extends DomainException {

    public KycSessionExpiredException(String message) {
        super(message);
    }
}
