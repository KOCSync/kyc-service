package com.influencer.kyc.core.domain.exception;

/**
 * Phiên KYC đã terminal (Approved/Declined/In Review/Abandoned) —
 * không verify lại (api layer map → 409 KYC_001).
 */
public class KycAlreadyCompletedException extends DomainException {

    public KycAlreadyCompletedException(String message) {
        super(message);
    }
}
