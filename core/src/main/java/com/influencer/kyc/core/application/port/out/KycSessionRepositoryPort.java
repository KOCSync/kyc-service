package com.influencer.kyc.core.application.port.out;

import com.influencer.kyc.core.domain.model.KycVerification;

import java.util.Optional;
import java.util.UUID;

/** Outbound lưu phiên KYC (adapter JPA ở infra) — 1 dòng / KOC. */
public interface KycSessionRepositoryPort {

    Optional<KycVerification> findByKocId(UUID kocId);

    KycVerification save(KycVerification verification);
}
