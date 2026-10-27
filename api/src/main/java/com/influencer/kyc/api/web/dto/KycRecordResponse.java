package com.influencer.kyc.api.web.dto;

import com.influencer.kyc.core.domain.model.KycStatus;

import java.util.UUID;

/**
 * Bản ghi KYC trả qua internal API — contract với koc-service (facade):
 * status = null khi KOC chưa verify lần nào.
 */
public record KycRecordResponse(UUID kocId, KycStatus status, String decisionSummary,
                                String documentHash) {
}
