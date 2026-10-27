package com.influencer.kyc.infra.persistence.repository;

import com.influencer.kyc.infra.persistence.entity.KycAuditLogJpaEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

/** Append-only â€” chá»‰ dÃ¹ng save(), khÃ´ng cÃ³ delete/update method. */
public interface KycAuditLogJpaRepository extends JpaRepository<KycAuditLogJpaEntity, UUID> {
}
