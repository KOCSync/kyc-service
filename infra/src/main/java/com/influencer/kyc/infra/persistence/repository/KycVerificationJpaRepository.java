package com.influencer.kyc.infra.persistence.repository;

import com.influencer.kyc.infra.persistence.entity.KycVerificationJpaEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface KycVerificationJpaRepository extends JpaRepository<KycVerificationJpaEntity, UUID> {

    KycVerificationJpaEntity findByKocId(UUID kocId);
}
