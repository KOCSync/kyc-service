package com.influencer.kyc.core.domain.model;

/**
 * Trạng thái KYC của KOC (đủ 10 giá trị theo docs.didit.me). Map từ status Didit CHỈ qua
 * {@link DiditStatusMapper}.
 */
public enum KycStatus {

    NOT_STARTED,
    IN_PROGRESS,
    AWAITING_USER,
    APPROVED,
    DECLINED,
    IN_REVIEW,
    RESUBMITTED,
    ABANDONED,
    EXPIRED,
    KYC_EXPIRED;

    /** Terminal = không nhận verify mới (trả 409 KYC_001). */
    public boolean isTerminal() {
        return this == APPROVED || this == DECLINED || this == IN_REVIEW || this == ABANDONED;
    }
}
