package com.influencer.kyc.infra.persistence.adapter;

import com.influencer.kyc.core.application.port.out.KycSessionRepositoryPort;
import com.influencer.kyc.core.domain.model.KycVerification;
import com.influencer.kyc.infra.persistence.entity.KycVerificationJpaEntity;
import com.influencer.kyc.infra.persistence.repository.KycVerificationJpaRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/** Adapter JPA cho phiên KYC. */
@Component
@Transactional(readOnly = true)
public class KycVerificationRepositoryAdapter implements KycSessionRepositoryPort {

    private final KycVerificationJpaRepository jpaRepository;

    public KycVerificationRepositoryAdapter(KycVerificationJpaRepository jpaRepository) {
        this.jpaRepository = jpaRepository;
    }

    @Override
    @Transactional
    public KycVerification save(KycVerification verification) {
        KycVerificationJpaEntity entity = jpaRepository.findById(verification.getId())
                .map(existing -> {
                    existing.apply(verification);
                    return existing;
                })
                .orElseGet(() -> KycVerificationJpaEntity.from(verification));
        return jpaRepository.save(entity).toDomain();
    }

    @Override
    public Optional<KycVerification> findByKocId(UUID kocId) {
        return Optional.ofNullable(jpaRepository.findByKocId(kocId)).map(KycVerificationJpaEntity::toDomain);
    }
}
