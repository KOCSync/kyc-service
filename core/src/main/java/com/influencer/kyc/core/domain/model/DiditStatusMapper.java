package com.influencer.kyc.core.domain.model;

import com.influencer.kyc.core.domain.exception.DiditException;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Bộ so khớp DUY NHẤT status Didit → {@link KycStatus}, dùng chung cho mọi luồng:
 * webhook (HostedKycWebhook), xác minh đồng bộ (KycSessionService), khôi phục phiên
 * (HostedKycProvider.recover) và đối soát hằng ngày (HostedKycReconciliationService).
 *
 * <p>So khớp KHÔNG phân biệt hoa thường, gộp mọi khoảng trắng (kể cả Unicode như NBSP)
 * thành 1 dấu cách và bỏ đầu/cuối, vd "Kyc Expired" / "KYC Expired" / " approved ".
 * Đủ 10 giá trị theo docs.didit.me. Rỗng hoặc lạ → không đoán bừa.</p>
 */
public final class DiditStatusMapper {

    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\p{Z}]+");

    private static final Map<String, KycStatus> KNOWN = Map.of(
            "not started", KycStatus.NOT_STARTED,
            "in progress", KycStatus.IN_PROGRESS,
            "awaiting user", KycStatus.AWAITING_USER,
            "approved", KycStatus.APPROVED,
            "declined", KycStatus.DECLINED,
            "in review", KycStatus.IN_REVIEW,
            "resubmitted", KycStatus.RESUBMITTED,
            "abandoned", KycStatus.ABANDONED,
            "expired", KycStatus.EXPIRED,
            "kyc expired", KycStatus.KYC_EXPIRED);

    private DiditStatusMapper() {
    }

    /** Chuẩn hoá để so khớp; null → chuỗi rỗng. */
    public static String normalize(String diditStatus) {
        if (diditStatus == null) return "";
        return WHITESPACE.matcher(diditStatus).replaceAll(" ").strip().toLowerCase(Locale.ROOT);
    }

    /** true khi status rỗng/null/chỉ khoảng trắng (payload hỏng, khác với status lạ). */
    public static boolean isBlank(String diditStatus) {
        return normalize(diditStatus).isEmpty();
    }

    /** Status đã biết → KycStatus; rỗng hoặc lạ → Optional.empty(). */
    public static Optional<KycStatus> tryMap(String diditStatus) {
        return Optional.ofNullable(KNOWN.get(normalize(diditStatus)));
    }

    /** Status đã biết → KycStatus; rỗng hoặc lạ → DiditException (không kèm giá trị thô). */
    public static KycStatus map(String diditStatus) {
        if (isBlank(diditStatus)) {
            throw new DiditException("Didit trả về status rỗng");
        }
        return tryMap(diditStatus)
                .orElseThrow(() -> new DiditException("Trạng thái Didit không nhận diện được"));
    }
}
