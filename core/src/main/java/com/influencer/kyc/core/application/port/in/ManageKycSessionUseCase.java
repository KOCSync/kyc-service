package com.influencer.kyc.core.application.port.in;

import com.influencer.kyc.core.domain.model.KycVerification;

import java.util.UUID;

/** Verify KYC đồng bộ qua Didit Standalone APIs (ID Verification + Face Match). */
public interface ManageKycSessionUseCase {

    /**
     * Xác thực CCCD + selfie trong 1 request: gọi id-verification (front/back)
     * → face-match (selfie vs chân dung từ CCCD) → gộp snapshot → applyDecision
     * (cập nhật phiên + hash CCCD + audit + đối chiếu tax). Phiên đã terminal
     * → 409 KYC_001.
     *
     * @param kocId   hồ sơ KOC cần verify (facade koc-service đã map userId → kocId)
     * @param actorId user_id KOC đang đăng nhập (audit) — nullable
     */
    KycVerification verify(UUID kocId, UUID actorId, byte[] frontImage,
                           byte[] backImage, byte[] selfieImage);
}
