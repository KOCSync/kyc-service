package com.influencer.kyc.core.application.port.out;

import com.influencer.kyc.core.domain.model.KycAuditLog;

/** Outbound append-only cho `kyc_audit_log` — chỉ append, không update/delete. */
public interface KycAuditLogPort {

    void append(KycAuditLog log);
}
