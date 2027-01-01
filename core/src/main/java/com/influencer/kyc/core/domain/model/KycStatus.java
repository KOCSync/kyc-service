package com.influencer.kyc.core.domain.model;

import com.influencer.kyc.core.domain.exception.DiditException;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Trạng thái KYC của KOC — map từ status của Didit (so khớp không phân biệt hoa thường/khoảng trắng)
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
     * Map status Didit → KycStatus. So khớp KHÔNG phân biệt hoa thường và bỏ qua khoảng trắng
     * thừa (đầu/cuối, nhiều khoảng trắng liền nhau), vd "Kyc Expired" / "KYC Expired" / " approved ".
     * Rỗng hoặc không nhận diện được → DiditException (fail rõ thay vì đoán bừa).
     */
    public static KycStatus fromDidit(String diditStatus) {
        String normalized = normalizeDidit(diditStatus);
        if (normalized.isEmpty()) {
            throw new DiditException("Didit trả về status rỗng");
        }
        return switch (normalized) {
            case "not started" -> NOT_STARTED;
            case "in progress" -> IN_PROGRESS;
            case "awaiting user" -> AWAITING_USER;
            case "approved" -> APPROVED;
            case "declined" -> DECLINED;
            case "in review" -> IN_REVIEW;
            case "resubmitted" -> RESUBMITTED;
            case "abandoned" -> ABANDONED;
            case "expired" -> EXPIRED;
            case "kyc expired" -> KYC_EXPIRED;
            default -> throw new DiditException("Trạng thái Didit không nhận diện được");
        };
    }

    /**
     * Chuẩn hoá status Didit để so khớp: gộp mọi khoảng trắng (kể cả Unicode như NBSP) thành
     * 1 dấu cách, bỏ đầu/cuối, về chữ thường. null → chuỗi rỗng.
     */
    public static String normalizeDidit(String diditStatus) {
        if (diditStatus == null) return "";
        return WHITESPACE.matcher(diditStatus).replaceAll(" ").strip().toLowerCase(Locale.ROOT);
    }

    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\p{Z}]+");

    /** Terminal = không nhận verify mới (trả 409 KYC_001). */
    public boolean isTerminal() {
        return this == APPROVED || this == DECLINED || this == IN_REVIEW || this == ABANDONED;
    }
}
