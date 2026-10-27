package com.influencer.kyc.core.domain.model;

import com.influencer.kyc.core.domain.exception.DiditException;

/**
 * Trạng thái KYC của KOC — map từ status case-sensitive của Didit
 * (đủ 10 giá trị theo docs.didit.me).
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

    /**
     * Map strict, case-sensitive theo docs Didit — thiếu giá trị → DiditException
     * (fail rõ thay vì đoán bừa).
     */
    public static KycStatus fromDidit(String diditStatus) {
        if (diditStatus == null || diditStatus.isBlank()) {
            throw new DiditException("Didit trả về status rỗng");
        }
        return switch (diditStatus) {
            case "Not Started" -> NOT_STARTED;
            case "In Progress" -> IN_PROGRESS;
            case "Awaiting User" -> AWAITING_USER;
            case "Approved" -> APPROVED;
            case "Declined" -> DECLINED;
            case "In Review" -> IN_REVIEW;
            case "Resubmitted" -> RESUBMITTED;
            case "Abandoned" -> ABANDONED;
            case "Expired" -> EXPIRED;
            case "Kyc Expired" -> KYC_EXPIRED;
            default -> throw new DiditException("Trạng thái Didit không nhận diện được: '" + diditStatus + "'");
        };
    }

    /** Terminal = không nhận verify mới (trả 409 KYC_001). */
    public boolean isTerminal() {
        return this == APPROVED || this == DECLINED || this == IN_REVIEW || this == ABANDONED;
    }
}
