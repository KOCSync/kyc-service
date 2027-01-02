package com.influencer.kyc.core.application.port.out;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface HostedKycPort {
    record Session(UUID kocId, UUID reservationId, String environment, String sessionId,
                   String url, String status, Instant expiresAt, String documentHash) {
        public Session(UUID kocId, UUID reservationId, String environment, String sessionId,
                       String url, String status, Instant expiresAt) {
            this(kocId, reservationId, environment, sessionId, url, status, expiresAt, null);
        }
        public String effectiveStatus() {
            return "sandbox".equals(environment) ? "SANDBOX_" + status : status;
        }
        public boolean canRenew(Instant now) {
            return sessionId != null && (switch (status) {
                case "EXPIRED", "ABANDONED", "KYC_EXPIRED" -> true;
                case "NOT_STARTED", "IN_PROGRESS", "AWAITING_USER", "RESUBMITTED" ->
                        expiresAt != null && !expiresAt.isAfter(now);
                default -> false;
            });
        }
    }

    Optional<Session> find(UUID kocId, String environment);
    boolean reserve(UUID kocId, UUID reservationId, String environment, Instant now);
    boolean renew(UUID kocId, UUID previousReservationId, UUID reservationId, String environment, Instant now);
    boolean claimRecovery(UUID reservationId, String environment, Instant now);
    void attach(UUID reservationId, String sessionId, String url, Instant expiresAt);
    void attachRecovered(UUID reservationId, HostedKycProviderPort.Created recovered);
    boolean update(String sessionId, String environment, String status, Instant eventTime, String documentHash);

    /**
     * Phiên đã có session_id, đang ở trạng thái chờ (NOT_STARTED, IN_PROGRESS, AWAITING_USER, RESUBMITTED,
     * IN_REVIEW, AWAITING_WEBHOOK), không có event mới từ trước {@code stuckBefore} và chưa được đối soát
     * từ sau {@code stuckBefore}. Cũ nhất trước, tối đa {@code limit} phiên.
     */
    java.util.List<Session> findStuck(String environment, Instant stuckBefore, int limit);

    /** Ghi mốc đã đối soát để lần chạy sau (trong cùng ngưỡng) bỏ qua phiên này — idempotent. */
    void markReconciled(String sessionId, String environment, Instant reconciledAt);
}
