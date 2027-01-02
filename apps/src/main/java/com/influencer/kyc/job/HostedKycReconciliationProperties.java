package com.influencer.kyc.job;

import com.influencer.kyc.core.application.service.HostedKycReconciliationService;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.time.ZoneId;

/**
 * app.didit.hosted.reconciliation.* — job đối soát phiên KYC hosted kẹt ở trạng thái chờ.
 * Cron 6 trường kiểu Spring (giây phút giờ ngày tháng thứ), chạy theo {@code zone}.
 */
@ConfigurationProperties("app.didit.hosted.reconciliation")
public record HostedKycReconciliationProperties(boolean enabled, String cron, String zone,
                                                Duration stuckAfter, int batchSize) {
    public HostedKycReconciliationProperties {
        if (cron == null || cron.isBlank()) cron = "0 0 3 * * *";
        if (zone == null || zone.isBlank()) zone = "Asia/Ho_Chi_Minh";
        if (stuckAfter == null) stuckAfter = Duration.ofHours(24);
        if (batchSize == 0) batchSize = 50;
        if (enabled) {
            ZoneId.of(zone);
            if (stuckAfter.isZero() || stuckAfter.isNegative()) {
                throw new IllegalStateException("app.didit.hosted.reconciliation.stuck-after must be positive");
            }
            if (batchSize < 1 || batchSize > HostedKycReconciliationService.MAX_BATCH_SIZE) {
                throw new IllegalStateException("app.didit.hosted.reconciliation.batch-size must be between 1 and "
                        + HostedKycReconciliationService.MAX_BATCH_SIZE);
            }
        }
    }
}
