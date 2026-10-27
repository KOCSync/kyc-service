package com.influencer.kyc.core.application.port.in;

/**
 * Trạng thai KYC tra ve tu kyc-service —
 * status (APPROVED/DECLINED/...), decisionSummary, documentHash.
 */
public record KycStatusView(String status, String decisionSummary, String documentHash) {
}