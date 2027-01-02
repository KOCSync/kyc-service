package com.influencer.kyc.core.application.port.out;

import java.time.Instant;
import java.util.UUID;

public interface HostedKycProviderPort {
    record Created(String sessionId, String url, Instant expiresAt, String status) {
        public Created(String sessionId, String url, Instant expiresAt) {
            this(sessionId, url, expiresAt, "NOT_STARTED");
        }
    }
    /**
     * Kết quả phiên lấy từ GET /v3/session/{id}/decision/ (đã kiểm vendor_data/workflow/application/environment).
     *
     * @param status         status Didit thô — map CHỈ qua DiditStatusMapper; null nếu thiếu/sai kiểu
     * @param documentNumber số giấy tờ (chỉ để tính HMAC, KHÔNG log/lưu plaintext); null nếu chưa có
     */
    record RemoteDecision(String sessionId, String status, String documentNumber) {
        @Override
        public String toString() {
            return "RemoteDecision[sessionId=" + sessionId + ", status=" + status + "]";
        }
    }
    Created create(UUID reservationId);
    Created recover(UUID reservationId);
    /** Lỗi gọi/kiểm phản hồi → HostedKycUnavailableException (đã che dữ liệu nhạy cảm). */
    RemoteDecision fetchDecision(String sessionId, UUID reservationId);
}
