package com.influencer.kyc.infra.persistence.adapter;

import com.influencer.kyc.core.application.port.out.KycAuditLogPort;
import com.influencer.kyc.core.domain.model.KycAuditLog;
import com.influencer.kyc.infra.persistence.entity.KycAuditLogJpaEntity;
import com.influencer.kyc.infra.persistence.repository.KycAuditLogJpaRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Adapter append-only cho `kyc_audit_log` â€” chá»‰ insert, khÃ´ng update/delete. */
@Component
public class KycAuditLogAdapter implements KycAuditLogPort {

    private final KycAuditLogJpaRepository jpaRepository;

    public KycAuditLogAdapter(KycAuditLogJpaRepository jpaRepository) {
        this.jpaRepository = jpaRepository;
    }

    @Override
    @Transactional
    public void append(KycAuditLog log) {
        jpaRepository.save(KycAuditLogJpaEntity.from(log));
    }
}
