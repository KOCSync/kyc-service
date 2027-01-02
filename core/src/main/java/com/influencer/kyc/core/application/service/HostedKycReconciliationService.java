package com.influencer.kyc.core.application.service;

import com.influencer.kyc.core.application.port.out.HostedKycPort;
import com.influencer.kyc.core.application.port.out.HostedKycProviderPort;
import com.influencer.kyc.core.domain.model.DiditStatusMapper;
import com.influencer.kyc.core.domain.model.KycStatus;
import com.influencer.kyc.core.domain.util.DocumentHash;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Đối soát hằng ngày các phiên KYC hosted kẹt ở trạng thái chờ (Didit có thể đã hết lượt gửi lại
 * webhook, vd sau nhiều lần nhận 503): lấy kết quả phiên từ Didit và cập nhật qua
 * {@link DiditStatusMapper} — cùng bộ so khớp với webhook/khôi phục/verify đồng bộ.
 *
 * <p>Idempotent: mỗi phiên được ghi mốc đối soát nên lần chạy lại trong cùng ngưỡng bỏ qua;
 * cập nhật trạng thái đi qua {@link HostedKycPort#update} (đơn điệu, không lùi phiên đã quyết).
 * Phiên không xử lý được trả về trong {@link Summary#failures()} để tầng gọi log ERROR + metric.</p>
 */
public class HostedKycReconciliationService {

    /** Lý do không xử lý được — giá trị cố định, an toàn để log/tag metric. */
    public enum FailureReason { PROVIDER_UNAVAILABLE, UNKNOWN_STATUS, MISSING_DOCUMENT_NUMBER, SESSION_NOT_FOUND, INTERNAL_ERROR }

    public record Failure(String sessionId, String localStatus, FailureReason reason) {
    }

    public record Summary(int scanned, int updated, int unchanged, List<Failure> failures) {
    }

    public static final int MAX_BATCH_SIZE = 500;

    private final HostedKycPort sessions;
    private final HostedKycProviderPort provider;
    private final String environment;
    private final String documentHmacKey;
    private final Clock clock;

    public HostedKycReconciliationService(HostedKycPort sessions, HostedKycProviderPort provider,
                                          String environment, String documentHmacKey, Clock clock) {
        if (!"sandbox".equals(environment) && !"live".equals(environment)) {
            throw new IllegalArgumentException("Invalid KYC environment");
        }
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.provider = Objects.requireNonNull(provider, "provider");
        this.environment = environment;
        this.documentHmacKey = documentHmacKey;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * @param stuckAfter phiên không có event mới lâu hơn ngưỡng này thì coi là kẹt (phải > 0)
     * @param batchSize  số phiên tối đa mỗi lần chạy (1..{@value #MAX_BATCH_SIZE})
     */
    public Summary reconcile(Duration stuckAfter, int batchSize) {
        if (stuckAfter == null || stuckAfter.isZero() || stuckAfter.isNegative()) {
            throw new IllegalArgumentException("stuckAfter must be positive");
        }
        if (batchSize < 1 || batchSize > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("batchSize must be between 1 and " + MAX_BATCH_SIZE);
        }
        Instant now = clock.instant();
        List<HostedKycPort.Session> stuck = sessions.findStuck(environment, now.minus(stuckAfter), batchSize);
        int updated = 0;
        int unchanged = 0;
        var failures = new ArrayList<Failure>();
        for (var session : stuck) {
            Optional<FailureReason> failure;
            boolean changed;
            try {
                changed = reconcileOne(session, now);
                failure = Optional.empty();
            } catch (ReconcileFailure f) {
                changed = false;
                failure = Optional.of(f.reason);
            } catch (RuntimeException unexpected) {
                // Lỗi DB/không lường trước ở 1 phiên không được làm dừng cả lượt.
                changed = false;
                failure = Optional.of(FailureReason.INTERNAL_ERROR);
            }
            // Ghi mốc cả khi lỗi: xoay vòng sang phiên khác, lần sau (qua ngưỡng) thử lại và cảnh báo lại.
            try {
                sessions.markReconciled(session.sessionId(), environment, now);
            } catch (RuntimeException markFailed) {
                if (failure.isEmpty()) failure = Optional.of(FailureReason.INTERNAL_ERROR);
            }
            if (failure.isPresent()) {
                failures.add(new Failure(session.sessionId(), session.status(), failure.get()));
            } else if (changed) {
                updated++;
            } else {
                unchanged++;
            }
        }
        return new Summary(stuck.size(), updated, unchanged, List.copyOf(failures));
    }

    private boolean reconcileOne(HostedKycPort.Session session, Instant now) {
        HostedKycProviderPort.RemoteDecision remote;
        try {
            remote = provider.fetchDecision(session.sessionId(), session.reservationId());
        } catch (RuntimeException unavailable) {
            throw new ReconcileFailure(FailureReason.PROVIDER_UNAVAILABLE);
        }
        KycStatus mapped = DiditStatusMapper.tryMap(remote.status())
                .orElseThrow(() -> new ReconcileFailure(FailureReason.UNKNOWN_STATUS));
        String status = mapped.name();
        if (status.equals(session.status())) {
            return false;
        }
        String documentHash = null;
        if ("live".equals(environment) && mapped == KycStatus.APPROVED) {
            // Giống webhook: live APPROVED bắt buộc có hash CCCD, không duyệt khi thiếu.
            documentHash = DocumentHash.of(remote.documentNumber(), documentHmacKey);
            if (documentHash == null) throw new ReconcileFailure(FailureReason.MISSING_DOCUMENT_NUMBER);
        }
        if (!sessions.update(session.sessionId(), environment, status, now, documentHash)) {
            throw new ReconcileFailure(FailureReason.SESSION_NOT_FOUND);
        }
        return true;
    }

    private static final class ReconcileFailure extends RuntimeException {
        private final FailureReason reason;

        ReconcileFailure(FailureReason reason) {
            super(reason.name(), null, false, false);
            this.reason = reason;
        }
    }
}
