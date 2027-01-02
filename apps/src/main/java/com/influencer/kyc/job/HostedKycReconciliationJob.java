package com.influencer.kyc.job;

import com.influencer.kyc.core.application.port.out.JobLockPort;
import com.influencer.kyc.core.application.service.HostedKycReconciliationService;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Chạy đối soát Didit theo cron (mặc định 03:00 Asia/Ho_Chi_Minh). Nhiều pod: advisory lock
 * PostgreSQL, pod không lấy được khoá bỏ qua lượt. Phiên không xử lý được → log ERROR có cấu trúc
 * + metric {@code kyc.didit.reconciliation.failures} (notification-service chưa có kênh gửi admin).
 */
public class HostedKycReconciliationJob {

    /** Khoá advisory cố định cho job này (không trùng job khác trong kyc_db). */
    static final long LOCK_KEY = 0x4B59435245434F4EL; // "KYCRECON"

    private static final Logger log = LoggerFactory.getLogger(HostedKycReconciliationJob.class);

    private final HostedKycReconciliationService service;
    private final JobLockPort lock;
    private final HostedKycReconciliationProperties properties;
    private final MeterRegistry meters;
    private final String environment;

    public HostedKycReconciliationJob(HostedKycReconciliationService service, JobLockPort lock,
                                      HostedKycReconciliationProperties properties, MeterRegistry meters,
                                      String environment) {
        this.service = service;
        this.lock = lock;
        this.properties = properties;
        this.meters = meters;
        this.environment = environment;
    }

    @Scheduled(cron = "${app.didit.hosted.reconciliation.cron:0 0 3 * * *}",
            zone = "${app.didit.hosted.reconciliation.zone:Asia/Ho_Chi_Minh}")
    public void run() {
        try {
            boolean ran = lock.runExclusively(LOCK_KEY, this::reconcile);
            if (!ran) {
                log.info("Didit reconciliation skipped environment={} reason=lock_held_by_other_pod", environment);
                meters.counter("kyc.didit.reconciliation.runs", "environment", environment, "result", "skipped").increment();
            }
        } catch (RuntimeException failure) {
            // Lỗi cả lượt (DB/lock) — không để exception làm chết scheduler; cảnh báo như phiên lỗi.
            log.error("Didit reconciliation run failed environment={} failureType={}",
                    environment, failure.getClass().getSimpleName());
            meters.counter("kyc.didit.reconciliation.runs", "environment", environment, "result", "error").increment();
        }
    }

    void reconcile() {
        var summary = service.reconcile(properties.stuckAfter(), properties.batchSize());
        for (var failure : summary.failures()) {
            log.error("Didit reconciliation unresolved environment={} session={} localStatus={} reason={} action=manual_check",
                    environment, failure.sessionId(), failure.localStatus(), failure.reason());
            meters.counter("kyc.didit.reconciliation.failures", "environment", environment,
                    "reason", failure.reason().name()).increment();
        }
        meters.counter("kyc.didit.reconciliation.runs", "environment", environment, "result", "completed").increment();
        meters.counter("kyc.didit.reconciliation.sessions", "environment", environment, "result", "updated")
                .increment(summary.updated());
        log.info("Didit reconciliation completed environment={} scanned={} updated={} unchanged={} failed={} batchSize={}",
                environment, summary.scanned(), summary.updated(), summary.unchanged(), summary.failures().size(),
                properties.batchSize());
    }
}
