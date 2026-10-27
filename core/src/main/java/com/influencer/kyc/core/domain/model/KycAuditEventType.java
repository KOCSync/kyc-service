package com.influencer.kyc.core.domain.model;

/**
 * Loại event ghi vào `kyc_audit_log` (append-only, style audit_logs ERD mục 10).
 * Standalone — không webhook/purge nên không còn WEBHOOK_RECEIVED/PURGED.
 */
public enum KycAuditEventType {

    /** Tạo phiên verify mới. */
    SESSION_CREATED,
    /** Verify đồng bộ — snapshot Didit vừa được áp vào phiên. */
    STATUS_SYNCED,
    /** Mọi lỗi khi gọi Didit / xử lý decision / lookup nội bộ. */
    ERROR,
    /** Số CCCD khai báo (tax) lệch với CCCD đã verify qua Didit — đối chiếu. */
    DOCUMENT_MISMATCH
}
